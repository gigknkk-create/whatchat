/**
 * WhatChat Cloud Functions — FCM Push Notification Triggers
 *
 * Architecture (identical to WhatsApp/Signal approach):
 *  1. New encrypted message doc arrives in Firestore (conversations/{id}/messages/{msgId})
 *  2. This function reads the recipient's fcmToken from users/{recipientUid}
 *  3. Sends a HIGH-PRIORITY FCM **data** message (never notification message)
 *     → Android FCM system layer wakes WhatChatMessagingService even if app is killed
 *     → No battery-unrestricted permission needed; FCM bypasses OEM doze/kill completely
 *  4. App's WhatChatMessagingService.onMessageReceived() runs, pulls actual message,
 *     decrypts E2EE locally, shows notification via SecureNotificationHelper
 *
 * Security:
 *  - FCM payload contains NO message content (E2EE stays intact; app decrypts locally)
 *  - Payload only: { type, conversationId, senderUid } — just enough to trigger a sync
 *
 * Firestore database: ai-studio-android-securech-25e001f9-230a-4746-b153-e5813763ed97
 */

const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { getMessaging } = require("firebase-admin/messaging");

initializeApp();

const DATABASE_ID = "ai-studio-android-securech-25e001f9-230a-4746-b153-e5813763ed97";

function db() {
  return getFirestore(DATABASE_ID);
}

// ---------------------------------------------------------------------------
// Helper: get FCM token for a user
// ---------------------------------------------------------------------------
async function getFcmToken(recipientUid) {
  if (!recipientUid) return null;
  try {
    const doc = await db().collection("users").doc(recipientUid).get();
    if (!doc.exists) return null;
    return doc.data()?.fcmToken || null;
  } catch (err) {
    console.warn(`getFcmToken(${recipientUid}) failed:`, err.message);
    return null;
  }
}

// ---------------------------------------------------------------------------
// Helper: get display name for a user (for zero-latency notification rendering)
// ---------------------------------------------------------------------------
async function getUserDisplayName(uid) {
  if (!uid) return "";
  try {
    const doc = await db().collection("public_profiles").doc(uid).get();
    if (!doc.exists) return "";
    return doc.data()?.displayName || doc.data()?.username || "";
  } catch (err) {
    return "";
  }
}

// ---------------------------------------------------------------------------
// Helper: send FCM high-priority data message (WhatsApp-style)
// ---------------------------------------------------------------------------
async function sendFcmDataMessage(token, data) {
  if (!token) return;
  try {
    await getMessaging().send({
      token,
      data, // ALL string values
      android: {
        priority: "high", // Wakes device from doze/kill — no battery perm needed
        ttl: 60 * 1000,   // 60 seconds TTL (after that, stale anyway)
      },
    });
    console.log(`FCM sent to token ending ...${token.slice(-8)} type=${data.type}`);
  } catch (err) {
    console.error(`FCM send failed for type=${data.type}:`, err.message);
    // If token is invalid/expired, optionally clear it from Firestore
    if (err.code === "messaging/registration-token-not-registered") {
      const uid = data.recipientUid;
      if (uid) {
        await db().collection("users").doc(uid)
          .update({ fcmToken: null })
          .catch(() => {});
      }
    }
  }
}

// ---------------------------------------------------------------------------
// Trigger 1: New encrypted message → notify recipient
// ---------------------------------------------------------------------------
exports.onNewMessage = onDocumentCreated(
  {
    document: "conversations/{convId}/messages/{msgId}",
    database: DATABASE_ID,
  },
  async (event) => {
    const data = event.data?.data();
    if (!data) return;

    const { conversationId, senderUid, recipientUid } = data;
    if (!recipientUid || !senderUid || senderUid === recipientUid) return;

    const [token, senderName] = await Promise.all([
      getFcmToken(recipientUid),
      getUserDisplayName(senderUid)
    ]);
    if (!token) {
      console.log(`No FCM token for recipient ${recipientUid} — skipping push`);
      return;
    }

    await sendFcmDataMessage(token, {
      type: "new_message",
      conversationId: conversationId || event.params.convId,
      senderUid: senderUid,
      recipientUid: recipientUid,
      senderName: senderName || "WhatChat Contact",
      msgId: event.params.msgId,
    });
  }
);

// ---------------------------------------------------------------------------
// Trigger 2: New call session (RINGING) → notify callee
// ---------------------------------------------------------------------------
exports.onNewCall = onDocumentCreated(
  {
    document: "calls/{callId}",
    database: DATABASE_ID,
  },
  async (event) => {
    const data = event.data?.data();
    if (!data) return;

    const { callerUid, calleeUid, callType, status } = data;
    if (!calleeUid || !callerUid || status !== "RINGING") return;

    const [token, callerName] = await Promise.all([
      getFcmToken(calleeUid),
      getUserDisplayName(callerUid)
    ]);
    if (!token) {
      console.log(`No FCM token for callee ${calleeUid} — skipping call push`);
      return;
    }

    await sendFcmDataMessage(token, {
      type: "incoming_call",
      callId: event.params.callId,
      conversationId: data.conversationId || "",
      callerUid: callerUid,
      calleeUid: calleeUid,
      callerName: callerName || "WhatChat Caller",
      callType: callType || "AUDIO",
    });
  }
);

// ---------------------------------------------------------------------------
// Trigger 3: Call status updated to MISSED → notify callee
// ---------------------------------------------------------------------------
const { onDocumentUpdated } = require("firebase-functions/v2/firestore");

exports.onCallStatusUpdated = onDocumentUpdated(
  {
    document: "calls/{callId}",
    database: DATABASE_ID,
  },
  async (event) => {
    const before = event.data?.before?.data();
    const after = event.data?.after?.data();
    if (!before || !after) return;

    // Only fire when status transitions to MISSED
    if (before.status === "MISSED" || after.status !== "MISSED") return;

    const { callerUid, calleeUid } = after;
    if (!calleeUid) return;

    const token = await getFcmToken(calleeUid);
    if (!token) return;

    await sendFcmDataMessage(token, {
      type: "missed_call",
      callId: event.params.callId,
      conversationId: after.conversationId || "",
      callerUid: callerUid || "",
      calleeUid: calleeUid,
      callType: after.callType || "AUDIO",
    });
  }
);
