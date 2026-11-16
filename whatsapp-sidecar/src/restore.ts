import { readdir, readFile } from "node:fs/promises";
import path from "node:path";

// Sessions live only in memory, so a restarted sidecar used to come back with no socket at all while the core still
// showed the channel as CONNECTED: nothing came in, nothing went out, until someone called /sessions/{id}/start by hand.
// On boot we reopen every session that was already paired — its directory holds a creds.json with "me" (the paired
// account), which Baileys reuses without a new QR. Directories of channels that never finished pairing are skipped:
// those still need someone in front of the QR, and the core starts them when the channel is registered.

const CHANNEL_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export async function pairedSessionIds(root: string): Promise<string[]> {
  let entries;
  try {
    entries = await readdir(root, { withFileTypes: true });
  } catch {
    return []; // no sessions directory yet: nothing was ever paired
  }
  const ids: string[] = [];
  for (const entry of entries) {
    if (!entry.isDirectory() || !CHANNEL_ID.test(entry.name)) continue;
    try {
      const creds = JSON.parse(await readFile(path.join(root, entry.name, "creds.json"), "utf8"));
      if (creds?.me?.id) ids.push(entry.name);
    } catch {
      // no creds.json or unreadable: not paired, skip
    }
  }
  return ids.sort();
}

// One at a time, and a failure on one channel never stops the others. Logs only counts and channel ids — never the
// phone number/JID, like the rest of the sidecar.
export async function restoreSessions(root: string, start: (channelIdentityId: string) => Promise<void>): Promise<number> {
  const ids = await pairedSessionIds(root);
  let restored = 0;
  for (const id of ids) {
    try {
      await start(id);
      restored++;
    } catch (error) {
      console.error(`restore: failed to reopen session ${id}:`, error instanceof Error ? error.message : "unknown error");
    }
  }
  if (ids.length > 0) console.log(`restore: reopened ${restored}/${ids.length} paired session(s)`);
  return restored;
}
