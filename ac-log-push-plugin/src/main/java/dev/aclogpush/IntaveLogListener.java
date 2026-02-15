package dev.aclogpush;

import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;

public final class IntaveLogListener implements LogPushPlugin.ACAdapter {
  @Override
  public void register(JavaPlugin plugin) {
    plugin.getServer().getPluginManager().registerEvents(new DynamicListener((LogPushPlugin) plugin), plugin);
  }

  private static final class DynamicListener implements Listener {
    private final LogPushPlugin plugin;

    private DynamicListener(LogPushPlugin plugin) {
      this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onAny(Event event) {
      String name = event.getClass().getName();
      if ("de.jpx3.intave.access.check.event.IntaveViolationEvent".equals(name)) {
        handleViolation(event);
      } else if ("de.jpx3.intave.access.check.event.IntaveCommandExecutionEvent".equals(name)) {
        handleCommand(event);
      }
    }

    private void handleViolation(Event event) {
      String player = readPlayerName(event);
      String message = "type=violation"
        + " check=" + invokeString(event, "checkName")
        + " msg=" + invokeString(event, "compactMessage")
        + " details=" + invokeString(event, "details")
        + " vlBefore=" + invokeValue(event, "violationLevelBeforeViolation")
        + " vlAfter=" + invokeValue(event, "violationLevelAfterViolation");
      plugin.enqueue(player, System.currentTimeMillis(), message);
    }

    private void handleCommand(Event event) {
      String player = readPlayerName(event);
      String message = "type=command"
        + " check=" + invokeString(event, "violationCheck")
        + " command=" + invokeString(event, "command")
        + " violationMessage=" + invokeString(event, "violationMessage")
        + " violationDetails=" + invokeString(event, "violationDetails")
        + " activationVL=" + invokeValue(event, "activationVL")
        + " delayed=" + invokeValue(event, "delayedExecute");
      plugin.enqueue(player, System.currentTimeMillis(), message);
    }

    private String readPlayerName(Event event) {
      Object player = invoke(event, "player");
      if (player == null) {
        return "unknown";
      }
      try {
        Method getName = player.getClass().getMethod("getName");
        Object out = getName.invoke(player);
        return out == null ? "unknown" : String.valueOf(out);
      } catch (Exception ignored) {
        return "unknown";
      }
    }

    private String invokeString(Event event, String method) {
      Object v = invoke(event, method);
      return v == null ? "" : String.valueOf(v);
    }

    private Object invokeValue(Event event, String method) {
      Object v = invoke(event, method);
      return v == null ? "" : v;
    }

    private Object invoke(Event event, String method) {
      try {
        Method m = event.getClass().getMethod(method);
        return m.invoke(event);
      } catch (Exception ignored) {
        return null;
      }
    }
  }
}
