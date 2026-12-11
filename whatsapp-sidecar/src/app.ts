import express, { type Express } from "express";
import { startSession, getStatus, sendMessage, editMessage, deleteMessage, repairSession, type OutgoingAttachment } from "./sessionManager.js";
import { CHANNEL_ID } from "./repair.js";

// [{filename, mimetype, contentBase64}] → files; null when malformed. Absent = no files.
export function parseAttachments(raw: unknown): OutgoingAttachment[] | null {
  if (raw === undefined || raw === null) return [];
  if (!Array.isArray(raw) || raw.length > 10) return null;
  const files: OutgoingAttachment[] = [];
  for (const item of raw) {
    if (typeof item !== "object" || item === null) return null;
    const { filename, mimetype, contentBase64 } = item as Record<string, unknown>;
    if (typeof filename !== "string" || typeof mimetype !== "string" || typeof contentBase64 !== "string" || !filename || !contentBase64) return null;
    const content = Buffer.from(contentBase64, "base64");
    if (content.length === 0) return null;
    files.push({ filename, mimetype, content });
  }
  return files;
}

// Split out from index.ts so tests can build the app (and exercise its auth middleware)
// without binding a real port or requiring a live Baileys session.
export interface AppOps { repairSession: typeof repairSession }

export function createApp(internalToken: string, ops: AppOps = { repairSession }): Express {
  const app = express();
  // files travel as base64 inside the JSON (the core caps attachments at 16 MB in total → ~22 MB of base64)
  app.use(express.json({ limit: "25mb" }));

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

  // Re-pair the SAME channel (operator clicked "Reparear" in the dashboard): unlinks the current device, keeps its
  // credentials under .reparo and starts a session with a new QR. The id names a directory, so it must be a channel id.
  app.post("/sessions/:channelIdentityId/repair", async (req, res) => {
    const id = req.params.channelIdentityId;
    const { expectedPhoneNumber } = req.body ?? {};
    if (!CHANNEL_ID.test(id) || (expectedPhoneNumber !== undefined && expectedPhoneNumber !== null && typeof expectedPhoneNumber !== "string")) {
      res.status(400).json({ error: "a channel id and an optional expectedPhoneNumber string are required" });
      return;
    }
    try {
      const { logout } = await ops.repairSession(id, expectedPhoneNumber ?? null);
      res.status(202).json({ repairing: true, logout });
    } catch (error) {
      const message = error instanceof Error ? error.message : "unknown error";
      console.error(`failed to repair session ${id}:`, message);
      res.status(message.includes("already in progress") ? 409 : 500).json({ error: "failed to repair session" });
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
    const { to, text, attachments } = req.body ?? {};
    if (typeof to !== "string" || typeof text !== "string") {
      res.status(400).json({ error: "to and text are required" });
      return;
    }
    const files = parseAttachments(attachments);
    if (files === null) {
      res.status(400).json({ error: "attachments must be [{filename, mimetype, contentBase64}]" });
      return;
    }
    try {
      const externalMessageId = await sendMessage(req.params.channelIdentityId, to, text, files);
      res.json({ externalMessageId });
    } catch (error) {
      console.error(`failed to send message on session ${req.params.channelIdentityId}:`, error instanceof Error ? error.message : "unknown error");
      res.status(502).json({ error: error instanceof Error ? error.message : "failed to send message" });
    }
  });

  const WA_ID = /^[A-Za-z0-9]{1,64}$/;

  app.post("/sessions/:channelIdentityId/messages/:externalMessageId/edit", async (req, res) => {
    const { to, text } = req.body ?? {};
    if (typeof to !== "string" || !to || typeof text !== "string" || !text || !WA_ID.test(req.params.externalMessageId)) {
      res.status(400).json({ error: "to, text and a valid message id are required" });
      return;
    }
    try {
      await editMessage(req.params.channelIdentityId, to, req.params.externalMessageId, text);
      res.json({ edited: true });
    } catch (error) {
      res.status(502).json({ error: error instanceof Error ? error.message : "failed to edit message" });
    }
  });

  app.post("/sessions/:channelIdentityId/messages/:externalMessageId/delete", async (req, res) => {
    const { to } = req.body ?? {};
    if (typeof to !== "string" || !to || !WA_ID.test(req.params.externalMessageId)) {
      res.status(400).json({ error: "to and a valid message id are required" });
      return;
    }
    try {
      await deleteMessage(req.params.channelIdentityId, to, req.params.externalMessageId);
      res.json({ deleted: true });
    } catch (error) {
      res.status(502).json({ error: error instanceof Error ? error.message : "failed to delete message" });
    }
  });

  return app;
}
