import { createApp } from "./app.js";
import { restoreSessions } from "./restore.js";
import { SESSIONS_ROOT, startSession } from "./sessionManager.js";

const internalToken = process.env.SIDECAR_INTERNAL_TOKEN ?? "";
const app = createApp(internalToken);

const port = Number(process.env.PORT ?? 8091);
app.listen(port, () => {
  console.log(`whatsapp-sidecar listening on :${port}`);
  // reopen what was already paired: a restart (deploy, reboot) must not leave a CONNECTED channel without a socket
  void restoreSessions(SESSIONS_ROOT, startSession);
});
