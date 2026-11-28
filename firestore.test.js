const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_doclens_123";
const BOB_UID = "bob_doclens_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

test("Unauthenticated user cannot list, read, or write documents", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("documents").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("documents").doc("doc_1").set({
      userId: ALICE_UID,
      localId: "doc_1",
      title: "Passport Scan",
      docType: "SCAN",
      pageCount: 2,
      driveSynced: false,
      byteSize: 204800,
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Owner can create, list, partially update, and delete valid CloudDocument", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const docsCol = aliceDb.collection("users").doc(ALICE_UID).collection("documents");

  // Empty list query succeeds
  await assertSucceeds(docsCol.get());

  // Mirror Kotlin CloudSyncRepository create payload (no @DocumentId `id` field)
  await assertSucceeds(
    docsCol.doc("doc_1").set({
      userId: ALICE_UID,
      localId: "doc_1",
      title: "Q4 Financial Report",
      docType: "PDF",
      pageCount: 4,
      ocrText: "Revenue increased by 24% YoY.",
      tags: ["Finance", "Q4"],
      driveSynced: false,
      byteSize: 512000,
      createdAt: created,
      updatedAt: created,
    })
  );

  // List succeeds
  await assertSucceeds(docsCol.get());

  // Partial update preserving createdAt, userId, localId
  await assertSucceeds(
    docsCol.doc("doc_1").update({
      title: "Q4 Financial Report (Signed)",
      aiSummary: "Key metric: +24% YoY revenue.",
      driveSynced: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Delete succeeds
  await assertSucceeds(docsCol.doc("doc_1").delete());
});

test("Rejects @DocumentId id field, ghost keys, future timestamps, and immutable field mutation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const docsCol = aliceDb.collection("users").doc(ALICE_UID).collection("documents");

  // Reject extra @DocumentId 'id' field
  await assertFails(
    docsCol.doc("doc_bad_id").set({
      id: "doc_bad_id",
      userId: ALICE_UID,
      localId: "doc_bad_id",
      title: "Bad ID Field",
      docType: "SCAN",
      pageCount: 1,
      driveSynced: false,
      byteSize: 1024,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject ghost field
  await assertFails(
    docsCol.doc("doc_ghost").set({
      userId: ALICE_UID,
      localId: "doc_ghost",
      title: "Ghost",
      docType: "DOCX",
      pageCount: 1,
      driveSynced: false,
      byteSize: 1024,
      isAdmin: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject tampered future timestamp
  await assertFails(
    docsCol.doc("doc_future").set({
      userId: ALICE_UID,
      localId: "doc_future",
      title: "Future",
      docType: "PPTX",
      pageCount: 5,
      driveSynced: false,
      byteSize: 1024,
      createdAt: new Date(Date.now() + 60000),
      updatedAt: created,
    })
  );

  // Reject invalid docType
  await assertFails(
    docsCol.doc("doc_bad_type").set({
      userId: ALICE_UID,
      localId: "doc_bad_type",
      title: "Invalid Type",
      docType: "EXE",
      pageCount: 1,
      driveSynced: false,
      byteSize: 1024,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Create valid doc then test immutable createdAt / localId update rejection
  await assertSucceeds(
    docsCol.doc("doc_imm").set({
      userId: ALICE_UID,
      localId: "doc_imm",
      title: "Immutable Test",
      docType: "TXT",
      pageCount: 1,
      driveSynced: false,
      byteSize: 256,
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertFails(
    docsCol.doc("doc_imm").update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertFails(
    docsCol.doc("doc_imm").update({
      localId: "tampered_id",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Cross-user isolation: Bob cannot read, list, update, or delete Alice documents", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("documents").doc("alice_secret").set({
      userId: ALICE_UID,
      localId: "alice_secret",
      title: "Confidential Contract",
      docType: "PDF",
      pageCount: 3,
      driveSynced: false,
      byteSize: 4096,
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("documents").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("documents").doc("alice_secret").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("documents").doc("alice_secret").update({
      title: "Hijacked",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("documents").doc("alice_secret").delete());
});
