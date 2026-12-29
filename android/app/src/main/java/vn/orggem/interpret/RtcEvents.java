package vn.orggem.interpret;

import org.json.JSONException;
import org.json.JSONObject;

/** WebRTC carries translated speech on the media track, independent of these captions. */
final class RtcEvents {
    private RtcEvents() {}

    static void accept(String json, Engine.Listener listener) {
        if (json == null || json.length() > 128 * 1024) return;
        JSONObject event;
        try {
            event = new JSONObject(json);
        } catch (JSONException malformed) {
            // Never pass malformed channel messages or exception text to the UI.
            return;
        }
        String type = event.optString("type");
        switch (type) {
            case "session.input_transcript.delta", "session.output_transcript.delta" -> {
                if (event.opt("delta") instanceof String delta && !delta.isEmpty()) {
                    listener.onText(0, type.equals("session.input_transcript.delta"), delta);
                }
            }
            case "session.created", "session.updated" -> {
                JSONObject session = event.optJSONObject("session");
                JSONObject audio = session == null ? null : session.optJSONObject("audio");
                JSONObject output = audio == null ? null : audio.optJSONObject("output");
                if (output != null && output.has("language") && !"vi".equals(output.opt("language"))) {
                    listener.onStatus(2, "Phiên Ultra Live chưa đặt tiếng Việt. Hãy tạo mã phiên mới.");
                }
            }
            case "session.closed" -> listener.onStatus(2, "Phiên Ultra Live đã kết thúc. Hãy bắt đầu lại.");
            case "error" -> {
                JSONObject error = event.optJSONObject("error");
                String code = error == null ? "" : error.optString("code");
                listener.onStatus(2, switch (code) {
                    case "rate_limit_exceeded", "insufficient_quota" ->
                            "Đã vượt giới hạn OpenAI. Hãy kiểm tra số dư và số phiên đang mở.";
                    case "expired_token", "invalid_client_secret", "invalid_api_key" ->
                            "Mã phiên đã hết hạn hoặc không hợp lệ. Hãy bắt đầu lại.";
                    default -> "OpenAI từ chối phiên Ultra Live. Hãy thử lại hoặc chọn Dịch nhanh.";
                });
            }
        }
    }
}
