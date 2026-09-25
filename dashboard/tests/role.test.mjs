import assert from "node:assert/strict";
import { test } from "node:test";
import { dashboardRoleFromToken } from "../src/auth/tokenRole.ts";
import { assignableRoles, can, canManageUser } from "../src/lib/permissions.ts";

function tokenWithRole(role) {
  const payload = Buffer.from(JSON.stringify({ role })).toString("base64url");
  return `header.${payload}.signature`;
}

test("recognizes every issued dashboard role for display", () => {
  for (const role of ["OWNER", "ADMIN", "OPERATOR", "VIEWER", "BILLING"]) assert.equal(dashboardRoleFromToken(tokenWithRole(role)), role);
});

test("treats malformed or unknown roles as having no permissions", () => {
  assert.equal(dashboardRoleFromToken("broken"), null);
  assert.equal(dashboardRoleFromToken(tokenWithRole("ROOT")), null);
  assert.equal(can(null, "channels:read"), false);
});

test("permission matrix mirrors the server", () => {
  assert.equal(can("OWNER", "users:manage"), true);
  assert.equal(can("ADMIN", "integrations:manage"), true);
  assert.equal(can("OPERATOR", "contacts:manage"), true);
  assert.equal(can("OPERATOR", "channels:manage"), false);
  assert.equal(can("OPERATOR", "audit:read"), false);
  assert.equal(can("VIEWER", "audit:read"), true);
  assert.equal(can("VIEWER", "contacts:manage"), false);
  assert.equal(can("BILLING", "channels:read"), false);
  assert.equal(can("BILLING", "billing:read"), true);
});

test("user administration follows the OWNER > ADMIN hierarchy", () => {
  assert.deepEqual([...assignableRoles("OWNER")], ["OWNER", "ADMIN", "OPERATOR", "VIEWER", "BILLING"]);
  assert.deepEqual([...assignableRoles("ADMIN")], ["OPERATOR", "VIEWER", "BILLING"]);
  assert.deepEqual([...assignableRoles("OPERATOR")], []);
  assert.equal(canManageUser("ADMIN", "OWNER"), false);
  assert.equal(canManageUser("ADMIN", "ADMIN"), false);
  assert.equal(canManageUser("ADMIN", "VIEWER"), true);
  assert.equal(canManageUser("OWNER", "ADMIN"), true);
  assert.equal(canManageUser("VIEWER", "VIEWER"), false);
});
