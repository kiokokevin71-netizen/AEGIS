const {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_aegis_123";
const BOB_UID = "bob_aegis_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

let testEnv;

function validSignalPayload(overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    symbol: "Volatility 75 Index",
    timeframe: "M5",
    direction: "BUY",
    entryPrice: 124500.25,
    stopLoss: 124200.0,
    takeProfit: 125100.0,
    riskRewardRatio: 2.0,
    strategy: "EMA_RSI_BREAKOUT",
    confidence: 0.82,
    regime: "TRENDING_UP",
    rationale: "EMA9 crossed above EMA21 with RSI confirmation",
    status: "VALIDATED",
    sourceBroker: "Deriv.com Limited",
    ema9: 124480.0,
    ema21: 124420.0,
    ema50: 124300.0,
    rsi14: 58.4,
    atr14: 110.5,
    spreadPoints: 12.0,
    quoteAgeSec: 1,
    validationPassed: true,
    validationReasons: [],
    instrumentLockGeneration: 1,
    archived: false,
    candleEpoch: 1732700000,
    createdEpoch: 1732700005,
    expiresEpoch: 1732700605,
    updatedEpoch: 1732700005,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validAlertPayload(overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    category: "CRITICAL",
    severity: "CRITICAL",
    source: "execution_engine",
    symbol: "Volatility 75 Index",
    signalId: "sig-001",
    message: "Ambiguous MT5 order_send response requires reconciliation.",
    dedupKey: "ambiguous_exec:intent_1",
    createdEpoch: 1732700100,
    acknowledged: false,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users cannot read or write private signals and alerts", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    await adminDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-1").set(validSignalPayload());
    await adminDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-1").set(validAlertPayload());
  });

  const anonDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(anonDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-1").get());
  await assertFails(anonDb.collection("users").doc(ALICE_UID).collection("signals").get());
  await assertFails(anonDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-2").set(validSignalPayload()));
  await assertFails(anonDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-1").get());
  await assertFails(anonDb.collection("users").doc(ALICE_UID).collection("alerts").get());
  await assertFails(anonDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-2").set(validAlertPayload()));
  await assertFails(anonDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-1").update({ acknowledged: true }));
});

test("Cross-user isolation prevents bob from reading or modifying alice signals and alerts", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    await adminDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-1").set(validSignalPayload());
    await adminDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-1").set(validAlertPayload());
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("signals").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-2").set(validSignalPayload()));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("alerts").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-1").update({
      acknowledged: true,
      acknowledgedEpoch: 1732700500,
      acknowledgedBy: "bob",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Owner can create/read/update signal lifecycle without mutating createdAt or immutable fields", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const sigRef = aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-101");

  await assertSucceeds(sigRef.set(validSignalPayload()));
  await assertSucceeds(sigRef.get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("signals").get());

  await assertSucceeds(
    sigRef.update({
      status: "EXECUTED",
      executionTicket: 987654,
      executionIntentId: "intent-abc",
      instrumentLockGeneration: 1,
      archived: false,
      updatedEpoch: 1732700020,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Archiving / invalidating signal on instrument switch is allowed
  await assertSucceeds(
    sigRef.update({
      status: "CANCELLED",
      archived: true,
      invalidatedReason: "Instrument switched to EURUSD (gen 2)",
      instrumentLockGeneration: 2,
      updatedEpoch: 1732700030,
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Invalid lock metadata types/bounds fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-bad-gen").set(
      validSignalPayload({ instrumentLockGeneration: 0 })
    )
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-bad-arch").set(
      validSignalPayload({ archived: "yes" })
    )
  );

  // Tampering with createdAt or ghost field fails
  await assertFails(
    sigRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-bad").set(
      validSignalPayload({ id: "sig-bad" })
    )
  );
  await assertFails(sigRef.delete());
});

test("Owner can create, list, and acknowledge alerts while deletion is always denied", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const alertRef = aliceDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-201");

  await assertSucceeds(alertRef.set(validAlertPayload()));
  const snap = await assertSucceeds(alertRef.get());
  assert.equal(snap.data().acknowledged, false);

  await assertSucceeds(
    alertRef.update({
      acknowledged: true,
      acknowledgedEpoch: 1732700500,
      acknowledgedBy: "android",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  const afterAck = await assertSucceeds(alertRef.get());
  assert.equal(afterAck.data().acknowledged, true);
  assert.equal(afterAck.data().message, "Ambiguous MT5 order_send response requires reconciliation.");

  // Cannot mutate message or delete alert history
  await assertFails(
    alertRef.update({
      message: "tampered",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(alertRef.delete());
});

test("Owner profile read/write and validation bounds work; future timestamps and invalid enums fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);

  await assertSucceeds(
    profileRef.set({
      uid: ALICE_UID,
      email: "trader@example.com",
      displayName: "AEGIS Operator",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(profileRef.get());
  await assertFails(aliceDb.collection("users").get());

  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-over").set(
      validSignalPayload({ status: "BOGUS_STATUS" })
    )
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("alerts").doc("alt-over").set(
      validAlertPayload({ message: "x".repeat(605) })
    )
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig-future").set(
      validSignalPayload({ createdAt: new Date(Date.now() + 60000) })
    )
  );
});
