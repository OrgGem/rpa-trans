//! Realtime Translation is a continuous stream. There is no response.create or VAD commit.
use crate::{Result, FRAME};
use base64::{engine::general_purpose::STANDARD, Engine};
use futures_util::{SinkExt, StreamExt};
use rustls as _; // Enable only the ring TLS provider for tokio-tungstenite on Android.
use serde_json::{json, Value};
use std::time::Duration;
use tokio::{
    io::{AsyncRead, AsyncWrite},
    sync::mpsc,
    time::{interval, timeout, Instant},
};
use tokio_tungstenite::{
    connect_async_with_config,
    tungstenite::{
        client::IntoClientRequest, http::HeaderValue, protocol::WebSocketConfig, Error, Message,
    },
    WebSocketStream,
};

const ENDPOINT: &str = "wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate";
const NET: &str = "Kết nối dịch bị gián đoạn. Hãy kiểm tra mạng và thử lại.";
const AUTH: &str = "Mã phiên đã hết hạn hoặc không hợp lệ. Hãy bắt đầu lại. Nếu nhập mã thủ công, hãy thay mã mới.";
const BAD: &str = "Phản hồi dịch không đúng định dạng.";
const QUOTA: &str = "Đã vượt giới hạn API. Hãy kiểm tra hạn mức và số phiên đồng thời.";

#[derive(Debug, PartialEq)]
pub enum Delta {
    Input(String),
    Translation(String),
    Speech(Vec<u8>),
}

fn event(text: &str) -> Result<Value> {
    let value: Value = serde_json::from_str(text).map_err(|_| BAD)?;
    match value["type"].as_str().ok_or(BAD)? {
        "error" => Err(match value["error"]["code"].as_str().unwrap_or("") {
            "invalid_api_key" | "expired_token" | "invalid_client_secret" => AUTH,
            "rate_limit_exceeded" | "insufficient_quota" => QUOTA,
            _ => "OpenAI từ chối phiên dịch. Hãy kiểm tra mã phiên và quyền truy cập model.",
        }),
        "session.closed" => Err("Phiên dịch đã kết thúc. Hãy mở phiên mới để tiếp tục."),
        _ => Ok(value),
    }
}

fn parse(v: &Value) -> Result<Option<Delta>> {
    let part = || v["delta"].as_str().ok_or(BAD);
    Ok(Some(match v["type"].as_str() {
        Some("session.input_transcript.delta") => Delta::Input(part()?.to_owned()),
        Some("session.output_transcript.delta") => Delta::Translation(part()?.to_owned()),
        Some("session.output_audio.delta") => {
            for (field, expected) in [("channels", 1), ("sample_rate", 24000)] {
                if let Some(n) = v.get(field) {
                    if n.as_u64() != Some(expected) {
                        return Err(BAD);
                    }
                }
            }
            let pcm = STANDARD.decode(part()?).map_err(|_| BAD)?;
            if pcm.len() % 2 != 0 || pcm.len() > FRAME * 10 {
                return Err(BAD);
            }
            Delta::Speech(pcm)
        }
        _ => return Ok(None),
    }))
}

async fn wait_event<S: AsyncRead + AsyncWrite + Unpin>(
    ws: &mut WebSocketStream<S>,
    kind: &str,
) -> Result<Value> {
    loop {
        match ws.next().await {
            Some(Ok(Message::Text(text))) => {
                let v = event(&text)?;
                if v["type"] == kind {
                    return Ok(v);
                }
            }
            Some(Ok(Message::Ping(_) | Message::Pong(_))) => ws.flush().await.map_err(|_| NET)?,
            _ => return Err(NET),
        }
    }
}

async fn configure<S: AsyncRead + AsyncWrite + Unpin>(ws: &mut WebSocketStream<S>) -> Result<()> {
    wait_event(ws, "session.created").await?;
    let settings = json!({
        "type":"session.update",
        "session":{"audio":{
            "input":{"transcription":{"model":"gpt-realtime-whisper"},
                     "noise_reduction":{"type":"far_field"}},
            "output":{"language":"vi"}
        }}
    });
    ws.send(Message::text(settings.to_string()))
        .await
        .map_err(|_| NET)?;
    let applied = wait_event(ws, "session.updated").await?;
    if applied["session"]["audio"]["output"]["language"] != "vi" {
        return Err("Máy chủ chưa xác nhận đầu ra tiếng Việt.");
    }
    Ok(())
}

pub type Socket = WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>;

pub async fn connect(secret: &str) -> Result<Socket> {
    let mut request = ENDPOINT.into_client_request().map_err(|_| NET)?;
    let mut auth = HeaderValue::from_str(&format!("Bearer {secret}")).map_err(|_| AUTH)?;
    auth.set_sensitive(true);
    request.headers_mut().insert("Authorization", auth);
    let limits = WebSocketConfig::default()
        .max_message_size(Some(512 * 1024))
        .max_frame_size(Some(512 * 1024));
    let (mut ws, _) = connect_async_with_config(request, Some(limits), true)
        .await
        .map_err(|e| {
            if let Error::Http(response) = e {
                return match response.status().as_u16() {
                    401 | 403 => AUTH,
                    429 => QUOTA,
                    _ => NET,
                };
            }
            NET
        })?;
    configure(&mut ws).await?;
    Ok(ws)
}

fn append(frame: &[u8]) -> Message {
    Message::text(
        json!({
            "type": "session.input_audio_buffer.append",
            "audio": STANDARD.encode(frame)
        })
        .to_string(),
    )
}

pub type Reply = (usize, Result<Delta>);

pub async fn pump<S: AsyncRead + AsyncWrite + Unpin>(
    mut ws: WebSocketStream<S>,
    lane: usize,
    mut mic: mpsc::Receiver<Vec<u8>>,
    server: mpsc::Sender<Reply>,
) -> Result<()> {
    let mut ping = interval(Duration::from_secs(10));
    ping.reset(); // First keepalive after 10s, never race the first audio packet.
    let mut last = Instant::now();
    loop {
        tokio::select! {
            frame = mic.recv() => {
                let Some(frame) = frame else { return Ok(()); };
                timeout(Duration::from_secs(4),ws.send(append(&frame))).await.map_err(|_|NET)?.map_err(|_|NET)?;
            }
            msg = ws.next() => {
                last = Instant::now();
                match msg {
                    Some(Ok(Message::Text(text))) => {
                        if let Some(delta) = parse(&event(&text)?)? {
                            server.send((lane,Ok(delta))).await.map_err(|_|NET)?;
                        }
                    }
                    Some(Ok(Message::Ping(_))) => ws.flush().await.map_err(|_|NET)?,
                    Some(Ok(Message::Pong(_))) => (),
                    _ => return Err(NET)
                }
            }
            _ = ping.tick() => {
                if last.elapsed() > Duration::from_secs(30) {return Err(NET);}
                timeout(Duration::from_secs(4),ws.send(Message::Ping(Default::default()))).await.map_err(|_|NET)?.map_err(|_|NET)?;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio_tungstenite::tungstenite::protocol::Role;

    #[test]
    fn accepts_variable_pcm_and_rejects_invalid_data() {
        for n in [2, 600, 9600, 11520] {
            let pcm = vec![251; n];
            assert_eq!(
                parse(&json!({"type":"session.output_audio.delta","delta":STANDARD.encode(&pcm)})),
                Ok(Some(Delta::Speech(pcm)))
            );
        }
        for delta in ["aQ==", "not-base64"] {
            assert!(parse(&json!({"type":"session.output_audio.delta","delta":delta})).is_err());
        }
        assert!(
            parse(&json!({"type":"session.output_audio.delta","delta":"YWI=","channels":2}))
                .is_err()
        );
        assert!(event(r#"{"type":"error","error":{"message":"private"}}"#)
            .unwrap_err()
            .find("private")
            .is_none());
    }

    #[tokio::test]
    async fn mock_session_checks_language_silence_and_three_delta_types() {
        let (a, b) = tokio::io::duplex(65536);
        let mut client = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut server = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let fake = tokio::spawn(async move {
            server
                .send(Message::text(r#"{"type":"session.created"}"#))
                .await
                .unwrap();
            let request = event(server.next().await.unwrap().unwrap().to_text().unwrap()).unwrap();
            assert_eq!(request["session"]["audio"]["output"]["language"], "vi");
            assert_eq!(
                request["session"]["audio"]["input"]["transcription"]["model"],
                "gpt-realtime-whisper"
            );
            server.send(Message::text(r#"{"type":"session.updated","session":{"audio":{"output":{"language":"vi"}}}}"#)).await.unwrap();
            let sent = wait_event(&mut server, "session.input_audio_buffer.append")
                .await
                .unwrap();
            assert_eq!(
                STANDARD.decode(sent["audio"].as_str().unwrap()).unwrap(),
                vec![0; FRAME]
            );
            for (kind, part) in [
                ("input_transcript", "你好"),
                ("output_transcript", " Xin chào"),
                ("output_audio", "YWI="),
            ] {
                server
                    .send(Message::text(
                        json!({"type":format!("session.{kind}.delta"),"delta":part}).to_string(),
                    ))
                    .await
                    .unwrap();
            }
            server
                .send(Message::text(r#"{"type":"session.closed"}"#))
                .await
                .unwrap();
        });
        configure(&mut client).await.unwrap();
        let (mic, rx) = mpsc::channel(1);
        let (tx, mut out) = mpsc::channel(4);
        mic.send(vec![0; FRAME]).await.unwrap();
        let res = timeout(Duration::from_secs(2), pump(client, 2, rx, tx))
            .await
            .unwrap();
        assert!(res.is_err());
        fake.await.unwrap();
        for delta in [
            Delta::Input("你好".into()),
            Delta::Translation(" Xin chào".into()),
            Delta::Speech(b"ab".to_vec()),
        ] {
            assert_eq!(out.recv().await, Some((2, Ok(delta))));
        }
    }
}
