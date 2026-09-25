import { createApp } from "./app.js";

const internalToken = process.env.SIDECAR_INTERNAL_TOKEN ?? "";
const app = createApp(internalToken);

const port = Number(process.env.PORT ?? 8091);
app.listen(port, () => {
  console.log(`whatsapp-sidecar listening on :${port}`);
});
