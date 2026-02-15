package dev.aclogpush;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class HttpUtil {
  private final String host;
  private final int port;
  private final String path;
  private final String expectedResponseIp;
  private final int connectTimeoutMs;
  private final int readTimeoutMs;

  public HttpUtil(String host, int port, String path, String expectedResponseIp, int connectTimeoutMs, int readTimeoutMs) {
    this.host = host;
    this.port = port;
    this.path = path;
    this.expectedResponseIp = expectedResponseIp;
    this.connectTimeoutMs = connectTimeoutMs;
    this.readTimeoutMs = readTimeoutMs;
  }

  public Result postJsonArray(List<String> jsonObjects, String bearerToken, String hmacSecret) throws IOException {
    String payload = toJsonArray(jsonObjects);
    byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);

    Socket socket = new Socket();
    socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
    socket.setSoTimeout(readTimeoutMs);

    try {
      String remoteIp = socket.getInetAddress().getHostAddress();
      if (!isExpectedOrigin(remoteIp, expectedResponseIp)) {
        return Result.reject("unexpected origin ip " + remoteIp);
      }

      BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream());
      BufferedInputStream in = new BufferedInputStream(socket.getInputStream());

      StringBuilder request = new StringBuilder();
      request.append("POST ").append(path.startsWith("/") ? path : "/" + path).append(" HTTP/1.1\r\n");
      request.append("Host: ").append(host).append(":").append(port).append("\r\n");
      request.append("Connection: close\r\n");
      request.append("Content-Type: application/json\r\n");
      request.append("Content-Length: ").append(payloadBytes.length).append("\r\n");
      if (bearerToken != null && !bearerToken.trim().isEmpty()) {
        request.append("Authorization: Bearer ").append(bearerToken.trim()).append("\r\n");
      }
      if (hmacSecret != null && !hmacSecret.trim().isEmpty()) {
        request.append("X-Signature: sha256=").append(hmacSha256(payloadBytes, hmacSecret.trim())).append("\r\n");
      }
      request.append("\r\n");

      out.write(request.toString().getBytes(StandardCharsets.UTF_8));
      out.write(payloadBytes);
      out.flush();

      int status = readHttpStatus(in);
      String body = readHttpBody(in).trim();

      if (status != 200) {
        return Result.reject("status=" + status);
      }
      if (!"ok".equals(body)) {
        return Result.reject("body_not_ok");
      }
      return Result.ok();
    } finally {
      socket.close();
    }
  }

  private String toJsonArray(List<String> jsonObjects) {
    StringBuilder sb = new StringBuilder();
    sb.append('[');
    for (int i = 0; i < jsonObjects.size(); i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append(jsonObjects.get(i));
    }
    sb.append(']');
    return sb.toString();
  }

  private int readHttpStatus(BufferedInputStream in) throws IOException {
    String statusLine = readLine(in);
    if (statusLine == null) {
      return 0;
    }
    String[] parts = statusLine.split(" ");
    if (parts.length < 2) {
      return 0;
    }
    try {
      return Integer.parseInt(parts[1]);
    } catch (NumberFormatException ignored) {
      return 0;
    }
  }

  private String readHttpBody(BufferedInputStream in) throws IOException {
    int contentLength = -1;
    String line;
    while ((line = readLine(in)) != null) {
      if (line.isEmpty()) {
        break;
      }
      String lower = line.toLowerCase();
      if (lower.startsWith("content-length:")) {
        String value = line.substring("content-length:".length()).trim();
        try {
          contentLength = Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
          contentLength = -1;
        }
      }
    }

    if (contentLength >= 0) {
      byte[] bodyBytes = new byte[contentLength];
      int total = 0;
      while (total < contentLength) {
        int n = in.read(bodyBytes, total, contentLength - total);
        if (n < 0) {
          break;
        }
        total += n;
      }
      return new String(bodyBytes, 0, total, StandardCharsets.UTF_8);
    }

    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    byte[] buf = new byte[512];
    int n;
    while ((n = in.read(buf)) > 0) {
      baos.write(buf, 0, n);
    }
    return new String(baos.toByteArray(), StandardCharsets.UTF_8);
  }

  private String readLine(BufferedInputStream in) throws IOException {
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    int ch;
    while ((ch = in.read()) != -1) {
      if (ch == '\n') {
        break;
      }
      if (ch != '\r') {
        baos.write(ch);
      }
    }
    if (ch == -1 && baos.size() == 0) {
      return null;
    }
    return new String(baos.toByteArray(), StandardCharsets.UTF_8);
  }

  private boolean isExpectedOrigin(String responseIp, String expectedIpOrHost) {
    if (expectedIpOrHost == null || expectedIpOrHost.trim().isEmpty()) {
      return true;
    }
    String expected = expectedIpOrHost.trim();
    if (expected.equals(responseIp)) {
      return true;
    }
    try {
      InetAddress[] addrs = InetAddress.getAllByName(expected);
      for (InetAddress addr : addrs) {
        if (responseIp.equals(addr.getHostAddress())) {
          return true;
        }
      }
    } catch (Exception ignored) {
      return false;
    }
    return false;
  }

  private String hmacSha256(byte[] data, String secret) {
    try {
      Mac hmac = Mac.getInstance("HmacSHA256");
      hmac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      byte[] sign = hmac.doFinal(data);
      StringBuilder sb = new StringBuilder();
      for (byte b : sign) {
        sb.append(String.format("%02x", b));
      }
      return sb.toString();
    } catch (Exception ignored) {
      return "";
    }
  }

  public static final class Result {
    public final boolean accepted;
    public final String reason;

    private Result(boolean accepted, String reason) {
      this.accepted = accepted;
      this.reason = reason;
    }

    public static Result ok() {
      return new Result(true, "");
    }

    public static Result reject(String reason) {
      return new Result(false, reason);
    }
  }
}
