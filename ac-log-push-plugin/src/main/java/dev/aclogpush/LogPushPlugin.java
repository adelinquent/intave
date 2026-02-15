package dev.aclogpush;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

public final class LogPushPlugin extends JavaPlugin {
  private final Queue<RawLog> inMemoryQueue = new ConcurrentLinkedQueue<RawLog>();
  private final Map<String, ACAdapter> adapters = new HashMap<String, ACAdapter>();

  private HttpUtil httpUtil;
  private File fallbackFile;

  private long schedulerTaskId = -1;
  private long retryNotBeforeMs = 0L;
  private int retrySeconds = 0;

  @Override
  public void onEnable() {
    saveDefaultConfig();
    FileConfiguration cfg = getConfig();

    fallbackFile = new File(getDataFolder(), "failed-buffer.jsonl");
    httpUtil = new HttpUtil(
      cfg.getString("push.host", "127.0.0.1"),
      cfg.getInt("push.port", 8080),
      cfg.getString("push.path", "/api/ac/logs"),
      cfg.getString("push.expected-response-ip", "127.0.0.1"),
      cfg.getInt("push.connect-timeout-ms", 3000),
      cfg.getInt("push.read-timeout-ms", 3000)
    );

    registerAdapters();

    int everySeconds = Math.max(1, cfg.getInt("push.interval-seconds", 2));
    schedulerTaskId = Bukkit.getScheduler().runTaskTimerAsynchronously(this, new Runnable() {
      @Override
      public void run() {
        flushBatch();
      }
    }, 20L, everySeconds * 20L).getTaskId();

    getLogger().info("ACLogPush started");
  }

  @Override
  public void onDisable() {
    if (schedulerTaskId != -1) {
      Bukkit.getScheduler().cancelTask((int) schedulerTaskId);
    }
    persistToFallback(pollMemory(Integer.MAX_VALUE));
  }

  private void registerAdapters() {
    adapters.put("Intave", new IntaveLogListener());

    for (Map.Entry<String, ACAdapter> entry : adapters.entrySet()) {
      Plugin plugin = getServer().getPluginManager().getPlugin(entry.getKey());
      if (plugin != null && plugin.isEnabled()) {
        entry.getValue().register(this);
        getLogger().info("Registered adapter: " + entry.getKey());
      }
    }
  }

  public void enqueue(String player, long timestamp, String message) {
    String token = getConfig().getString("push.token", "");
    RawLog log = new RawLog(token, player, timestamp, message);
    inMemoryQueue.offer(log);
  }

  private void flushBatch() {
    if (System.currentTimeMillis() < retryNotBeforeMs) {
      return;
    }

    int batchSize = Math.max(1, getConfig().getInt("push.batch-size", 100));
    List<String> batch = readFallback(batchSize);
    if (batch.size() < batchSize) {
      batch.addAll(pollMemory(batchSize - batch.size()));
    }
    if (batch.isEmpty()) {
      return;
    }

    HttpUtil.Result result;
    try {
      result = httpUtil.postJsonArray(
        batch,
        getConfig().getString("push.token", ""),
        getConfig().getString("push.hmac-secret", "")
      );
    } catch (IOException e) {
      persistToFallback(batch);
      scheduleRetry();
      getLogger().warning("Push failed: " + e.getMessage());
      return;
    }

    if (!result.accepted) {
      persistToFallback(batch);
      scheduleRetry();
      getLogger().warning("Push rejected: " + result.reason);
      return;
    }

    retrySeconds = 0;
    retryNotBeforeMs = 0L;
  }

  private void scheduleRetry() {
    int initial = Math.max(1, getConfig().getInt("push.initial-backoff-seconds", 2));
    int max = Math.max(initial, getConfig().getInt("push.max-backoff-seconds", 60));
    if (retrySeconds == 0) {
      retrySeconds = initial;
    } else {
      retrySeconds = Math.min(max, retrySeconds * 2);
    }
    retryNotBeforeMs = System.currentTimeMillis() + retrySeconds * 1000L;
  }

  private List<String> pollMemory(int max) {
    List<String> out = new ArrayList<String>();
    for (int i = 0; i < max; i++) {
      RawLog log = inMemoryQueue.poll();
      if (log == null) {
        break;
      }
      out.add(log.toJson());
    }
    return out;
  }

  private synchronized void persistToFallback(List<String> jsonLines) {
    if (jsonLines.isEmpty()) {
      return;
    }
    ensureDataFolder();
    BufferedWriter writer = null;
    try {
      writer = new BufferedWriter(new FileWriter(fallbackFile, true));
      for (String line : jsonLines) {
        writer.write(line);
        writer.newLine();
      }
    } catch (IOException e) {
      getLogger().warning("Fallback write failed: " + e.getMessage());
    } finally {
      if (writer != null) {
        try {
          writer.close();
        } catch (IOException ignored) {
        }
      }
    }
  }

  private synchronized List<String> readFallback(int max) {
    List<String> take = new ArrayList<String>();
    if (!fallbackFile.exists() || max <= 0) {
      return take;
    }

    Queue<String> rest = new LinkedList<String>();
    BufferedReader reader = null;
    try {
      reader = new BufferedReader(new FileReader(fallbackFile));
      String line;
      while ((line = reader.readLine()) != null) {
        if (take.size() < max) {
          take.add(line);
        } else {
          rest.offer(line);
        }
      }
    } catch (IOException e) {
      getLogger().warning("Fallback read failed: " + e.getMessage());
      return new ArrayList<String>();
    } finally {
      if (reader != null) {
        try {
          reader.close();
        } catch (IOException ignored) {
        }
      }
    }

    rewriteFallback(rest);
    return take;
  }

  private synchronized void rewriteFallback(Queue<String> lines) {
    ensureDataFolder();
    if (lines.isEmpty()) {
      if (fallbackFile.exists()) {
        fallbackFile.delete();
      }
      return;
    }

    BufferedWriter writer = null;
    try {
      writer = new BufferedWriter(new FileWriter(fallbackFile, false));
      while (!lines.isEmpty()) {
        writer.write(lines.poll());
        writer.newLine();
      }
    } catch (IOException e) {
      getLogger().warning("Fallback rewrite failed: " + e.getMessage());
    } finally {
      if (writer != null) {
        try {
          writer.close();
        } catch (IOException ignored) {
        }
      }
    }
  }

  private void ensureDataFolder() {
    if (!getDataFolder().exists()) {
      getDataFolder().mkdirs();
    }
  }

  public interface ACAdapter {
    void register(JavaPlugin plugin);
  }

  private static final class RawLog {
    private final String token;
    private final String player;
    private final long timestamp;
    private final String message;
    private final String idempotencyKey;

    private RawLog(String token, String player, long timestamp, String message) {
      this.token = token == null ? "" : token;
      this.player = player == null ? "unknown" : player;
      this.timestamp = timestamp > 0 ? timestamp : System.currentTimeMillis();
      this.message = message == null ? "" : message;
      this.idempotencyKey = sha256(this.token + "|" + this.player + "|" + this.timestamp + "|" + this.message);
    }

    private String toJson() {
      return "{" +
        "\"token\":\"" + esc(token) + "\"," +
        "\"player\":\"" + esc(player) + "\"," +
        "\"timestamp\":" + timestamp + "," +
        "\"message\":\"" + esc(message) + "\"," +
        "\"idempotencyKey\":\"" + idempotencyKey + "\"" +
        "}";
    }

    private static String esc(String in) {
      return in.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String sha256(String source) {
      try {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = digest.digest(source.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
          sb.append(String.format("%02x", b));
        }
        return sb.toString();
      } catch (Exception ignored) {
        return UUID.randomUUID().toString().replace("-", "");
      }
    }
  }
}
