const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_001";
const BOB_UID = "bob_uid_002";
const EVE_UID = "eve_uid_003";
const CONV_ID = "alice_uid_001_bob_uid_002";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

const pastDate = (offsetMs = 5000) => new Date(Date.now() - offsetMs);
const futureDate = () => new Date(Date.now() + 60000);

const sampleKey = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE" + "A".repeat(48);
const sampleSig = "MEUCIQ" + "B".repeat(64);
const sampleSha256 = "a".repeat(64);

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

// 1. Unauthenticated Isolation
test("Unauthenticated user cannot read or write any collection", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("users").doc(ALICE_UID).get());
  await assertFails(unauth.collection("public_profiles").doc(ALICE_UID).get());
  await assertFails(unauth.collection("usernames").doc("alice").get());
  await assertFails(unauth.collection("public_keys").doc(ALICE_UID).get());
  await assertFails(unauth.collection("conversations").where("participantUids", "array-contains", ALICE_UID).get());
  await assertFails(unauth.collection("calls").where("participantUids", "array-contains", ALICE_UID).get());
});

// 2. Private User Profile (PII Isolation + Anti-Update-Gap)
test("UserPrivate: owner CRUD works; cross-user PII read & ghost fields rejected", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const ts = pastDate(10000);

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_sec",
      email: "alice@example.com",
      readReceiptsEnabled: true,
      typingIndicatorsEnabled: true,
      lastSeenVisible: true,
      notificationsEnabled: true,
      messagePreviewEnabled: false,
      callNotificationsEnabled: true,
      themeMode: "DARK",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Owner read & partial settings update succeed
  await assertSucceeds(alice.collection("users").doc(ALICE_UID).get());
  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).update({
      readReceiptsEnabled: false,
      themeMode: "LIGHT",
      updatedAt: pastDate(1000),
    })
  );

  // Cross-user PII read MUST fail
  await assertFails(bob.collection("users").doc(ALICE_UID).get());
  // Unfiltered list on /users MUST fail
  await assertFails(alice.collection("users").get());
  // Shadow update with ghost field MUST fail
  await assertFails(
    alice.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: pastDate(500),
    })
  );
  // Immutable createdAt mutation MUST fail
  await assertFails(
    alice.collection("users").doc(ALICE_UID).update({
      createdAt: pastDate(500),
      updatedAt: pastDate(500),
    })
  );
  // Future timestamp MUST fail
  await assertFails(
    alice.collection("users").doc(ALICE_UID).update({
      themeMode: "SYSTEM",
      updatedAt: futureDate(),
    })
  );
});

// 3. Public Profiles & Username Registry (No Blanket List / No Impersonation)
test("PublicProfile & Usernames: single-doc lookup succeeds; blanket list & spoofing fail", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const ts = pastDate(10000);

  await assertSucceeds(
    alice.collection("usernames").doc("alice_sec").set({
      userId: ALICE_UID,
      username: "alice_sec",
      createdAt: ts,
    })
  );

  await assertSucceeds(
    alice.collection("public_profiles").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_sec",
      displayName: "Alice Vance",
      statusMessage: "End-to-end encrypted",
      online: true,
      lastSeenVisible: true,
      lastSeen: ts,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Bob looks up username and fetches Alice's public profile by UID
  await assertSucceeds(bob.collection("usernames").doc("alice_sec").get());
  await assertSucceeds(bob.collection("public_profiles").doc(ALICE_UID).get());

  // Blanket listing usernames or public_profiles MUST fail
  await assertFails(bob.collection("usernames").get());
  await assertFails(bob.collection("public_profiles").get());

  // Bob cannot claim username as Alice or overwrite Alice's profile
  await assertFails(
    bob.collection("usernames").doc("spoof_user").set({
      userId: ALICE_UID,
      username: "spoof_user",
      createdAt: ts,
    })
  );
  await assertFails(
    bob.collection("public_profiles").doc(ALICE_UID).update({
      displayName: "Hacked",
      updatedAt: pastDate(1000),
    })
  );
});

// 4. Public Identity Keys & One-Time PreKeys (X3DH)
test("PublicKeyBundle & OneTimePreKeys: owner publishes, peer consumes OPK once", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const ts = pastDate(10000);

  await assertSucceeds(
    alice.collection("public_keys").doc(ALICE_UID).set({
      userId: ALICE_UID,
      deviceId: "dev_android_01",
      identityPublicKey: sampleKey,
      signedPreKeyPublic: sampleKey,
      signedPreKeySignature: sampleSig,
      signedPreKeyId: 1,
      keyFingerprint: "12345 67890 12345 67890",
      algorithm: "X3DH-P256-AES256GCM-DR-v1",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  await assertSucceeds(
    alice.collection("public_keys").doc(ALICE_UID).collection("one_time_prekeys").doc("opk_1").set({
      userId: ALICE_UID,
      prekeyId: "opk_1",
      publicKey: sampleKey,
      consumed: false,
      createdAt: ts,
    })
  );

  // Bob can fetch Alice's public key bundle & query unconsumed prekeys
  await assertSucceeds(bob.collection("public_keys").doc(ALICE_UID).get());
  await assertSucceeds(
    bob.collection("public_keys").doc(ALICE_UID)
      .collection("one_time_prekeys")
      .where("consumed", "==", false)
      .get()
  );

  // Bob consumes opk_1 atomically
  await assertSucceeds(
    bob.collection("public_keys").doc(ALICE_UID)
      .collection("one_time_prekeys").doc("opk_1")
      .update({
        consumed: true,
        consumedBy: BOB_UID,
      })
  );

  // Re-consuming or tampering with publicKey MUST fail
  await assertFails(
    bob.collection("public_keys").doc(ALICE_UID)
      .collection("one_time_prekeys").doc("opk_1")
      .update({
        consumed: true,
        consumedBy: EVE_UID,
      })
  );
  await assertFails(
    bob.collection("public_keys").doc(ALICE_UID).update({
      identityPublicKey: sampleKey,
      updatedAt: pastDate(500),
    })
  );
});

// 5. Conversations, Encrypted Messages & Encrypted Attachments
test("Conversations, Messages & Attachments: participant-only access, action-based updates, Eve blocked", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const eve = testEnv.authenticatedContext(EVE_UID).firestore();
  const ts = pastDate(10000);

  // Checking non-existent conversation before creation succeeds; non-participant read after creation fails
  await assertSucceeds(alice.collection("conversations").doc(CONV_ID).get());

  await assertSucceeds(
    alice.collection("conversations").doc(CONV_ID).set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: ALICE_UID,
      lastMessageKind: "NONE",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Conversation with valid disappearingSeconds creates and updates successfully
  await assertSucceeds(
    alice.collection("conversations").doc("alice_bob_disappearing").set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: ALICE_UID,
      lastMessageKind: "NONE",
      disappearingSeconds: 86400,
      createdAt: ts,
      updatedAt: ts,
    })
  );
  await assertSucceeds(
    bob.collection("conversations").doc("alice_bob_disappearing").update({
      disappearingSeconds: 604800,
      updatedAt: pastDate(500),
    })
  );
  // Conversation with invalid disappearingSeconds (< 0 or > 315360000) fails
  await assertFails(
    alice.collection("conversations").doc("alice_bob_invalid_disp").set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: ALICE_UID,
      lastMessageKind: "NONE",
      disappearingSeconds: -1,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Scoped conversation list query matches Kotlin repository
  await assertSucceeds(
    alice.collection("conversations").where("participantUids", "array-contains", ALICE_UID).get()
  );
  // Unfiltered conversation list MUST fail
  await assertFails(alice.collection("conversations").get());
  // Eve cannot read Alice-Bob conversation
  await assertFails(eve.collection("conversations").doc(CONV_ID).get());

  // Alice uploads encrypted attachment
  await assertSucceeds(
    alice.collection("conversations").doc(CONV_ID).collection("attachments").doc("att_1").set({
      conversationId: CONV_ID,
      uploaderUid: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      encryptedPayloadBase64: "U2VjcmV0RW5jcnlwdGVkSW1hZ2VCeXRlcw==",
      iv: "MTIzNDU2Nzg5MDEy",
      ciphertextSha256: sampleSha256,
      sizeBytes: 1024,
      createdAt: ts,
    })
  );
  await assertSucceeds(bob.collection("conversations").doc(CONV_ID).collection("attachments").doc("att_1").get());
  await assertFails(eve.collection("conversations").doc(CONV_ID).collection("attachments").doc("att_1").get());

  // Alice sends encrypted message
  await assertSucceeds(
    alice.collection("conversations").doc(CONV_ID).collection("messages").doc("msg_1").set({
      conversationId: CONV_ID,
      senderUid: ALICE_UID,
      recipientUid: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      ciphertext: "ZW5jcnlwdGVkX3BheWxvYWQ=",
      iv: "MTIzNDU2Nzg5MDEy",
      senderRatchetPubKey: sampleKey,
      senderIdentityPubKey: sampleKey,
      senderEphemeralPubKey: sampleKey,
      messageNumber: 0,
      chainIndex: 0,
      protocolVersion: 1,
      messageKind: "TEXT",
      status: "SENT",
      edited: false,
      deleted: false,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Bob lists messages with participantUids filter (mirrors Kotlin repo)
  await assertSucceeds(
    bob.collection("conversations").doc(CONV_ID).collection("messages")
      .where("participantUids", "array-contains", BOB_UID)
      .get()
  );

  // Bob marks message READ with readAt and adds emoji reaction
  await assertSucceeds(
    bob.collection("conversations").doc(CONV_ID).collection("messages").doc("msg_1").update({
      status: "READ",
      reaction: "🔒",
      readAt: pastDate(1000),
      updatedAt: pastDate(1000),
    })
  );

  // Bob CANNOT edit Alice's ciphertext
  await assertFails(
    bob.collection("conversations").doc(CONV_ID).collection("messages").doc("msg_1").update({
      ciphertext: "dGFtcGVyZWQ=",
      edited: true,
      updatedAt: pastDate(500),
    })
  );

  // Alice CAN edit her own message ciphertext
  await assertSucceeds(
    alice.collection("conversations").doc(CONV_ID).collection("messages").doc("msg_1").update({
      ciphertext: "ZWRpdGVkX2NpcGhlcnRleHQ=",
      iv: "OTg3NjU0MzIxMDEy",
      edited: true,
      updatedAt: pastDate(500),
    })
  );

  // Alice sends an AUDIO message with optional readAt
  await assertSucceeds(
    alice.collection("conversations").doc(CONV_ID).collection("messages").doc("msg_audio").set({
      conversationId: CONV_ID,
      senderUid: ALICE_UID,
      recipientUid: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      ciphertext: "ZW5jcnlwdGVkX2F1ZGlv",
      iv: "MTIzNDU2Nzg5MDEy",
      senderRatchetPubKey: sampleKey,
      senderIdentityPubKey: sampleKey,
      senderEphemeralPubKey: sampleKey,
      messageNumber: 1,
      chainIndex: 0,
      protocolVersion: 1,
      messageKind: "AUDIO",
      status: "SENT",
      edited: false,
      deleted: false,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Eve CANNOT read or inject messages
  await assertFails(eve.collection("conversations").doc(CONV_ID).collection("messages").doc("msg_1").get());
  await assertFails(
    eve.collection("conversations").doc(CONV_ID).collection("messages").doc("msg_spoof").set({
      conversationId: CONV_ID,
      senderUid: ALICE_UID,
      recipientUid: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      ciphertext: "c3Bvb2Y=",
      iv: "MTIzNDU2Nzg5MDEy",
      senderRatchetPubKey: sampleKey,
      senderIdentityPubKey: sampleKey,
      messageNumber: 1,
      chainIndex: 0,
      protocolVersion: 1,
      messageKind: "TEXT",
      status: "SENT",
      edited: false,
      deleted: false,
      createdAt: ts,
      updatedAt: ts,
    })
  );
});

// 6. Calls (WebRTC Signaling + ICE Candidates + Terminal State Locking)
test("CallSession & IceCandidates: caller/callee exchange >8KB SDP and ICE, Eve blocked, terminal lock holds", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const eve = testEnv.authenticatedContext(EVE_UID).firestore();
  const ts = pastDate(10000);
  const largeOfferSdp = "v=0\r\no=- 12345 2 IN IP4 127.0.0.1\r\n" + "a=fmtp:111 minptime=10\r\n".repeat(450);
  const largeAnswerSdp = "v=0\r\no=- 67890 2 IN IP4 127.0.0.1\r\n" + "a=fmtp:111 minptime=10\r\n".repeat(450);

  await assertSucceeds(
    alice.collection("calls").doc("call_1").set({
      conversationId: CONV_ID,
      callerUid: ALICE_UID,
      calleeUid: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      callType: "VIDEO",
      status: "RINGING",
      offerSdp: largeOfferSdp,
      callerKeyFingerprint: "98765 43210",
      durationSeconds: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Trickle ICE candidate exchange
  await assertSucceeds(
    alice.collection("calls").doc("call_1").collection("ice_candidates").doc("ice_a1").set({
      callId: "call_1",
      senderUid: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      sdpMid: "0",
      sdpMLineIndex: 0,
      candidate: "candidate:1 1 UDP 2122252543 192.168.1.10 54321 typ host",
      createdAt: ts,
    })
  );
  await assertSucceeds(
    bob.collection("calls").doc("call_1").collection("ice_candidates")
      .where("participantUids", "array-contains", BOB_UID)
      .get()
  );
  // Eve cannot read or spoof ICE candidates
  await assertFails(
    eve.collection("calls").doc("call_1").collection("ice_candidates").doc("ice_a1").get()
  );
  await assertFails(
    eve.collection("calls").doc("call_1").collection("ice_candidates").doc("ice_eve").set({
      callId: "call_1",
      senderUid: EVE_UID,
      participantUids: [ALICE_UID, EVE_UID],
      sdpMid: "0",
      sdpMLineIndex: 0,
      candidate: "candidate:spoof",
      createdAt: ts,
    })
  );

  // Bob lists calls with participant filter
  await assertSucceeds(
    bob.collection("calls").where("participantUids", "array-contains", BOB_UID).get()
  );
  // Eve cannot view call
  await assertFails(eve.collection("calls").doc("call_1").get());

  // Bob accepts call with >8KB answer SDP
  await assertSucceeds(
    bob.collection("calls").doc("call_1").update({
      status: "ACTIVE",
      answerSdp: largeAnswerSdp,
      updatedAt: pastDate(3000),
    })
  );

  // Alice ends call with duration
  await assertSucceeds(
    alice.collection("calls").doc("call_1").update({
      status: "ENDED",
      durationSeconds: 42,
      updatedAt: pastDate(1000),
    })
  );

  // Terminal state lock: ENDED call cannot be modified again
  await assertFails(
    alice.collection("calls").doc("call_1").update({
      status: "ACTIVE",
      answerSdp: "reopen",
      updatedAt: pastDate(500),
    })
  );
});

// 7. User Subcollections (Devices, Contacts, Blocked, ChatPrefs) & Reports
test("Owner subcollections and Reports enforce strict isolation", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const ts = pastDate(10000);

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).collection("devices").doc("dev_1").set({
      userId: ALICE_UID,
      deviceName: "Pixel 9 Pro",
      platform: "Android",
      keyFingerprint: "11111 22222 33333 44444",
      active: true,
      lastActiveAt: ts,
      createdAt: ts,
    })
  );

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).collection("contacts").doc(BOB_UID).set({
      contactUid: BOB_UID,
      username: "bob_dev",
      displayName: "Bob",
      createdAt: ts,
    })
  );

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).collection("blocked").doc(EVE_UID).set({
      blockedUid: EVE_UID,
      username: "eve_spam",
      createdAt: ts,
    })
  );

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).collection("chat_prefs").doc(CONV_ID).set({
      conversationId: CONV_ID,
      pinned: true,
      archived: false,
      muted: false,
      hidden: false,
      unreadCount: 0,
      clearedAtMillis: 0,
      disappearingSeconds: 86400,
      updatedAt: ts,
    })
  );

  // Preference update with valid disappearingSeconds succeeds
  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).collection("chat_prefs").doc(CONV_ID).update({
      disappearingSeconds: 604800,
      updatedAt: pastDate(500),
    })
  );

  // Preference update with invalid disappearingSeconds (< 0) fails
  await assertFails(
    alice.collection("users").doc(ALICE_UID).collection("chat_prefs").doc(CONV_ID).update({
      disappearingSeconds: -1,
      updatedAt: pastDate(500),
    })
  );

  await assertSucceeds(
    alice.collection("reports").doc("rep_1").set({
      reporterUid: ALICE_UID,
      reportedUid: EVE_UID,
      reason: "Suspicious impersonation attempt",
      conversationId: CONV_ID,
      createdAt: ts,
    })
  );

  // Owner list queries succeed
  await assertSucceeds(alice.collection("users").doc(ALICE_UID).collection("devices").get());
  await assertSucceeds(alice.collection("users").doc(ALICE_UID).collection("contacts").get());
  await assertSucceeds(alice.collection("users").doc(ALICE_UID).collection("blocked").get());
  await assertSucceeds(alice.collection("users").doc(ALICE_UID).collection("chat_prefs").get());
  await assertSucceeds(alice.collection("reports").where("reporterUid", "==", ALICE_UID).get());

  // Cross-user access MUST fail
  await assertFails(bob.collection("users").doc(ALICE_UID).collection("contacts").get());
  await assertFails(bob.collection("users").doc(ALICE_UID).collection("blocked").get());
  await assertFails(bob.collection("users").doc(ALICE_UID).collection("chat_prefs").get());
  await assertFails(bob.collection("reports").doc("rep_1").get());
});

// 8. Trusted Callers & INSTANT_AUDIO Authorization
test("TrustedCallers & INSTANT_AUDIO: owner grants/revokes access, only authorized caller can start INSTANT_AUDIO", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const eve = testEnv.authenticatedContext(EVE_UID).firestore();
  const ts = pastDate(10000);
  const offerSdp = "v=0\r\no=- 12345 2 IN IP4 127.0.0.1\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n";

  // Bob cannot initiate INSTANT_AUDIO before Alice grants permission
  await assertFails(
    bob.collection("calls").doc("instant_unauthorized").set({
      conversationId: CONV_ID,
      callerUid: BOB_UID,
      calleeUid: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      callType: "INSTANT_AUDIO",
      status: "RINGING",
      offerSdp,
      callerKeyFingerprint: "98765 43210",
      durationSeconds: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Alice grants Bob instant voice access
  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).collection("trusted_callers").doc(BOB_UID).set({
      ownerUid: ALICE_UID,
      allowedCallerUid: BOB_UID,
      enabled: true,
      updatedAt: ts,
    })
  );

  // Bob can get his own permission doc; Eve cannot read Bob's permission doc or list Alice's trusted callers
  await assertSucceeds(bob.collection("users").doc(ALICE_UID).collection("trusted_callers").doc(BOB_UID).get());
  await assertFails(eve.collection("users").doc(ALICE_UID).collection("trusted_callers").doc(BOB_UID).get());
  await assertFails(bob.collection("users").doc(ALICE_UID).collection("trusted_callers").get());
  await assertSucceeds(alice.collection("users").doc(ALICE_UID).collection("trusted_callers").get());

  // Bob CANNOT spoof Alice granting Eve permission
  await assertFails(
    bob.collection("users").doc(ALICE_UID).collection("trusted_callers").doc(EVE_UID).set({
      ownerUid: ALICE_UID,
      allowedCallerUid: EVE_UID,
      enabled: true,
      updatedAt: ts,
    })
  );

  // Authorized Bob CAN create an INSTANT_AUDIO call to Alice
  await assertSucceeds(
    bob.collection("calls").doc("instant_ok").set({
      conversationId: CONV_ID,
      callerUid: BOB_UID,
      calleeUid: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      callType: "INSTANT_AUDIO",
      status: "RINGING",
      offerSdp,
      callerKeyFingerprint: "98765 43210",
      durationSeconds: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Eve still CANNOT create an INSTANT_AUDIO call to Alice
  await assertFails(
    eve.collection("calls").doc("instant_eve").set({
      conversationId: "alice_uid_001_eve_uid_003",
      callerUid: EVE_UID,
      calleeUid: ALICE_UID,
      participantUids: [ALICE_UID, EVE_UID],
      callType: "INSTANT_AUDIO",
      status: "RINGING",
      offerSdp,
      callerKeyFingerprint: "98765 43210",
      durationSeconds: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Alice revokes Bob's instant voice access; Bob is blocked from INSTANT_AUDIO again
  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).collection("trusted_callers").doc(BOB_UID).update({
      enabled: false,
      updatedAt: pastDate(1000),
    })
  );
  await assertFails(
    bob.collection("calls").doc("instant_after_revoke").set({
      conversationId: CONV_ID,
      callerUid: BOB_UID,
      calleeUid: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      callType: "INSTANT_AUDIO",
      status: "RINGING",
      offerSdp,
      callerKeyFingerprint: "98765 43210",
      durationSeconds: 0,
      createdAt: pastDate(500),
      updatedAt: pastDate(500),
    })
  );
});

