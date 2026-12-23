package com.mrgeng.ledger;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

final class BaiduSyncClient {
    private static final int BLOCK_SIZE = 4 * 1024 * 1024;
    private static final int MAX_RESPONSE_SIZE = 64 * 1024 * 1024;
    private static final String API = "https://pan.baidu.com/rest/2.0/xpan/file";
    private static final String META_API = "https://pan.baidu.com/rest/2.0/xpan/multimedia";

    private final String token;
    private final String directory;
    private final String remotePath;

    BaiduSyncClient(String token, String appName) {
        String name = appName == null ? "" : appName.trim();
        if (name.isEmpty() || name.contains("/") || name.contains("\\")) {
            throw new IllegalArgumentException("应用名称不能为空，也不能包含斜杠");
        }
        this.token = token;
        this.directory = "/apps/" + name;
        this.remotePath = directory + "/ledger-sync.json";
    }

    String download() throws Exception {
        String listUrl = API + "?method=list&access_token=" + q(token)
                + "&dir=" + q(directory) + "&start=0&limit=1000";
        JSONObject listing;
        try {
            listing = apiJson(request(listUrl, "GET", null, null));
        } catch (ApiException e) {
            if (e.code == -9) return null;
            throw e;
        }
        JSONArray files = listing.optJSONArray("list");
        String fsId = null;
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.optJSONObject(i);
                if (file == null) continue;
                if (remotePath.equals(file.optString("path"))
                        || "ledger-sync.json".equals(file.optString("server_filename"))) {
                    fsId = file.optString("fs_id");
                    break;
                }
            }
        }
        if (fsId == null || fsId.isEmpty() || "0".equals(fsId)) return null;

        String metaUrl = META_API + "?method=filemetas&access_token=" + q(token)
                + "&fsids=" + q("[" + fsId + "]") + "&dlink=1";
        JSONObject meta = apiJson(request(metaUrl, "GET", null, null));
        JSONArray items = meta.optJSONArray("list");
        JSONObject item = items == null ? null : items.optJSONObject(0);
        String dlink = item == null ? "" : item.optString("dlink");
        if (dlink.isEmpty()) throw new IOException("网盘没有返回下载地址");
        dlink += (dlink.contains("?") ? "&" : "?") + "access_token=" + q(token);
        byte[] data = request(dlink, "GET", null, null);
        rejectErrorPayload(data);
        return new String(data, StandardCharsets.UTF_8);
    }

    void upload(String snapshot) throws Exception {
        byte[] data = snapshot.getBytes(StandardCharsets.UTF_8);
        int blockCount = Math.max(1, (data.length + BLOCK_SIZE - 1) / BLOCK_SIZE);
        String[] localMd5 = new String[blockCount];
        for (int i = 0; i < blockCount; i++) {
            localMd5[i] = md5(data, i * BLOCK_SIZE,
                    Math.min(BLOCK_SIZE, data.length - i * BLOCK_SIZE));
        }
        String localBlockList = new JSONArray(localMd5).toString();

        Map<String, String> precreateForm = form(
                "path", remotePath,
                "size", String.valueOf(data.length),
                "isdir", "0",
                "autoinit", "1",
                "rtype", "3",
                "block_list", localBlockList,
                "content-md5", md5(data, 0, data.length),
                "slice-md5", md5(data, 0, Math.min(256 * 1024, data.length))
        );
        JSONObject precreate = apiJson(request(apiUrl("precreate"), "POST",
                encodeForm(precreateForm), "application/x-www-form-urlencoded"));
        String uploadId = precreate.optString("uploadid");
        if (uploadId.isEmpty()) throw new IOException("网盘没有返回上传任务 ID");

        String locateUrl = "https://d.pcs.baidu.com/rest/2.0/pcs/file?method=locateupload"
                + "&appid=250528&access_token=" + q(token) + "&path=" + q(remotePath)
                + "&uploadid=" + q(uploadId) + "&upload_version=2.0";
        JSONObject locate = apiJson(request(locateUrl, "GET", null, null));
        String uploadHost = uploadHost(locate);

        JSONArray needed = precreate.optJSONArray("block_list");
        if (needed == null || needed.length() == 0) {
            needed = new JSONArray();
            needed.put(0);
        }
        String[] uploadedMd5 = localMd5.clone();
        for (int i = 0; i < needed.length(); i++) {
            int part = needed.optInt(i, -1);
            if (part < 0 || part >= blockCount) throw new IOException("网盘返回了无效分片序号");
            int offset = part * BLOCK_SIZE;
            int length = Math.min(BLOCK_SIZE, data.length - offset);
            byte[] block = new byte[length];
            System.arraycopy(data, offset, block, 0, length);
            String uploadUrl = uploadHost + "/rest/2.0/pcs/superfile2?method=upload"
                    + "&access_token=" + q(token) + "&type=tmpfile&path=" + q(remotePath)
                    + "&uploadid=" + q(uploadId) + "&partseq=" + part;
            JSONObject uploaded = apiJson(request(uploadUrl, "POST",
                    multipart(block), multipartContentType()));
            String serverMd5 = uploaded.optString("md5");
            if (!serverMd5.isEmpty()) uploadedMd5[part] = serverMd5;
        }

        Map<String, String> createForm = form(
                "path", remotePath,
                "size", String.valueOf(data.length),
                "isdir", "0",
                "rtype", "3",
                "uploadid", uploadId,
                "block_list", new JSONArray(uploadedMd5).toString(),
                "mode", "3"
        );
        apiJson(request(apiUrl("create"), "POST", encodeForm(createForm),
                "application/x-www-form-urlencoded"));
    }

    private String apiUrl(String method) {
        return API + "?method=" + method + "&access_token=" + q(token);
    }

    static JSONObject refreshAccessToken(String refreshToken, String appKey, String secretKey) throws Exception {
        String url = "https://openapi.baidu.com/oauth/2.0/token?grant_type=refresh_token"
                + "&refresh_token=" + q(refreshToken) + "&client_id=" + q(appKey)
                + "&client_secret=" + q(secretKey);
        JSONObject response = new JSONObject(new String(request(url, "GET", null, null), StandardCharsets.UTF_8));
        if (response.has("error")) {
            throw new IOException("令牌刷新失败：" + response.optString("error_description", response.optString("error")));
        }
        if (response.optString("access_token").isEmpty() || response.optString("refresh_token").isEmpty()) {
            throw new IOException("令牌刷新响应缺少必要字段");
        }
        return response;
    }

    private static String uploadHost(JSONObject locate) throws IOException, JSONException {
        JSONArray servers = locate.optJSONArray("servers");
        if (servers != null) {
            for (int i = 0; i < servers.length(); i++) {
                JSONObject item = servers.optJSONObject(i);
                String server = item == null ? "" : item.optString("server");
                if (server.startsWith("https://")) return trimSlash(server);
            }
        }
        String host = locate.optString("host");
        if (!host.isEmpty()) {
            return trimSlash(host.startsWith("https://") ? host : "https://" + host);
        }
        throw new IOException("网盘没有返回可用上传域名");
    }

    private static String trimSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static JSONObject apiJson(byte[] data) throws Exception {
        JSONObject object = new JSONObject(new String(data, StandardCharsets.UTF_8));
        int code = object.has("errno") ? object.optInt("errno") : object.optInt("error_code", 0);
        if (code != 0) {
            String message = object.optString("error_msg", object.optString("show_msg", ""));
            throw new ApiException(code, message);
        }
        return object;
    }

    private static void rejectErrorPayload(byte[] data) throws Exception {
        String text = new String(data, StandardCharsets.UTF_8).trim();
        if (!text.startsWith("{")) return;
        JSONObject object = new JSONObject(text);
        if (object.has("errno") || object.has("error_code")) apiJson(data);
    }

    private static byte[] request(String url, String method, byte[] body, String contentType)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setRequestMethod(method);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(45000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "pan.baidu.com");
            connection.setRequestProperty("Accept", "application/json, application/octet-stream");
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", contentType);
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body);
                }
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] response = readLimited(stream);
            if (status < 200 || status >= 300) {
                throw new IOException("网盘请求失败（HTTP " + status + "）");
            }
            return response;
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] readLimited(InputStream stream) throws IOException {
        if (stream == null) return new byte[0];
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            int total = 0, read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_RESPONSE_SIZE) throw new IOException("同步文件超过 64MB 安全限制");
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static byte[] multipart(byte[] data) throws IOException {
        String boundary = "----LedgerSyncBoundary7MA4YWxkTrZu0gW";
        byte[] head = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"ledger-sync.json\"\r\n"
                + "Content-Type: application/json\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream(head.length + data.length + tail.length);
        output.write(head);
        output.write(data);
        output.write(tail);
        return output.toByteArray();
    }

    private static String multipartContentType() {
        return "multipart/form-data; boundary=----LedgerSyncBoundary7MA4YWxkTrZu0gW";
    }

    private static Map<String, String> form(String... values) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i += 2) result.put(values[i], values[i + 1]);
        return result;
    }

    private static byte[] encodeForm(Map<String, String> form) {
        StringBuilder result = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (result.length() > 0) result.append('&');
            result.append(q(entry.getKey())).append('=').append(q(entry.getValue()));
        }
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String q(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String md5(byte[] data, int offset, int length) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        digest.update(data, offset, length);
        byte[] bytes = digest.digest();
        StringBuilder result = new StringBuilder(32);
        for (byte b : bytes) result.append(String.format("%02x", b & 0xff));
        return result.toString();
    }

    static final class ApiException extends IOException {
        final int code;

        ApiException(int code, String message) {
            super(message == null || message.isEmpty()
                    ? "网盘返回错误码 " + code : "网盘返回错误 " + code + "：" + message);
            this.code = code;
        }
    }
}
