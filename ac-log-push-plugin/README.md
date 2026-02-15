# AC Log Push Plugin (independent module)

Standalone Bukkit plugin for 1.8.9/Java 8.

- No hard dependency on Intave classes in compile-time code.
- Adapter layer for anticheats (`ACAdapter`) with Intave adapter implementation.
- Async batch push to VPS.
- JSONL fallback buffer for retries.
- Accept response only when origin IP matches config and response is exactly `HTTP 200` + body `ok`.

Build:

```bash
cd ac-log-push-plugin
../gradlew -p . clean jar
```
