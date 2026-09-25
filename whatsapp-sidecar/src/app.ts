import express, { type Express } from "express";
import { startSession, getStatus, sendMessage } from "./sessionManager.js";

// Split out from index.ts so tests can build the app (and exercise its auth middleware)
// without binding a real port or requiring a live Baileys session.
export function createApp(internalToken: string): Express {
  const app = express();
  app.use(express.json());

  app.use((req, res, next) => {
    if (req.path === "/health") return next();
    if (!internalToken || req.header("X-Internal-Token") !== internalToken) {
      return res.status(401).json({ error: "unauthorized" });
    }
    next();
  });

  app.get("/health", (_req, res) => {
    res.json({ status: "UP" });
  });

  // Internal API — never exposed publicly (see compose.yml: whatsapp-sidecar has no published
  // port, only reachable from messaging-core over the internal Docker network). Every route
  // below still requires X-Internal-Token via the middleware above — the network boundary
  // alone is never treated as authentication.
  app.post("/sessions/:channelIdentityId/start", async (req, res) => {
    try {
      await startSession(req.params.channelIdentityId);
      res.status(202).json({ started: true });
    } catch (error) {
      console.error(`failed to start session ${req.params.channelIdentityId}:`, error instanceof Error ? error.message : "unknown error");
      res.status(500).json({ error: "failed to start session" });
    }
  });

  app.get("/sessions/:channelIdentityId/status", (req, res) => {
    const status = getStatus(req.params.channelIdentityId);
    if (!status) {
      res.status(404).json({ error: "session not found" });
      return;
    }
    res.json(status);
  });

  app.post("/sessions/:channelIdentityId/messages", async (req, res) => {
    const { to, text } = req.body ?? {};
    if (typeof to !== "string" || typeof text !== "string") {
      res.status(400).json({ error: "to and text are required" });
      return;
    }
    try {
      const externalMessageId = await sendMessage(req.params.channelIdentityId, to, text);
      res.json({ externalMessageId });
    } catch (error) {
      console.error(`failed to send message on session ${req.params.channelIdentityId}:`, error instanceof Error ? error.message : "unknown error");
      res.status(502).json({ error: error instanceof Error ? error.message : "failed to send message" });
    }
  });

  return app;
}
