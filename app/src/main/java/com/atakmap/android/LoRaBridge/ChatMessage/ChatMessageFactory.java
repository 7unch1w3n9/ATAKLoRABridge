package com.atakmap.android.LoRaBridge.ChatMessage;

import android.os.Bundle;
import android.util.Log;

import com.atakmap.android.LoRaBridge.Database.ChatMessageEntity;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.cot.event.CotDetail;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/**
 * ChatMessageFactory
 *
 * Factory for converting between Cursor on Target (CoT) events and the
 * plugin's database entities.
 *
 * Phase 1:
 *   - Bidirectional mapping between GeoChat messages and ChatMessageEntity
 *   - Used for receiving GeoChat and presenting it in the plugin chat UI
 *   - Used for creating new messages from user input
 *
 * Phase 2 (planned):
 *   - LoRa specific message identifiers and metadata
 */
public class ChatMessageFactory {

    /**
     * Create a new ChatMessageEntity from user input.
     *
     * Direction: Plugin UI → Database
     *
     * @param senderUid        UID of the sender device
     * @param senderCallsign   Callsign of the sender
     * @param receiverUid      UID of the receiver (for example a contact or room)
     * @param receiverCallsign Display name of the receiver
     * @param message          Text content of the message
     * @param messageType      Message type (for example "text", "alert")
     * @return A fully initialized ChatMessageEntity with random id and current UTC timestamp
     */
    public static ChatMessageEntity fromUserInput(
            String senderUid,
            String senderCallsign,
            String receiverUid,
            String receiverCallsign,
            String message,
            String messageType
    ) {
        SimpleDateFormat sdf =
                new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));

        String timestamp = sdf.format(new Date());
        String id = UUID.randomUUID().toString();

        return new ChatMessageEntity(
                id,
                senderUid,
                senderCallsign,
                receiverUid,
                receiverCallsign,
                message,
                timestamp,
                messageType,
                "Plugin",
                null
        );
    }

    /**
     * Convert a CoT event into a ChatMessageEntity.
     *
     * Direction: GeoChat / CoT → Plugin DB
     *
     * Special handling:
     *  - If the event contains a "__plugin" detail with origin="Plugin"
     *    it is treated as a loopback of a message that the plugin
     *    already created, and is ignored (returns null).
     *  - If "__plugin.originalId" is present, it is used as the message id
     *    to support deduplication across LoRa hops.
     *
     * @param event  Incoming CoT event (GeoChat or other chat like message)
     * @param meta
     * @return A ChatMessageEntity, or null if parsing fails or should be skipped
     */
    public static ChatMessageEntity fromCotEvent(CotEvent event, Bundle meta) {
        if (event == null) return null;

        try {
            CotDetail detail = event.getDetail();

            String origin = null;
            CotDetail chatNode = detail.getFirstChildByName(0, "__chat");
            CotDetail loraNode = detail.getFirstChildByName(0, "__plugin");

            // Determine origin
            if (loraNode != null) {
                origin = loraNode.getAttribute("origin");
                // Ignore messages that the plugin originally generated
                if ("Plugin".equals(origin)) {
                    return null;
                }
            } else {
                origin = "GeoChat";
            }

            String senderCallsign = null;
            String senderUid = null;
            String message = null;

            // Prefer __chat node if present
            if (chatNode != null) {
                senderCallsign = chatNode.getAttribute("senderCallsign");

                // sender UID: explicit "sender" attribute if available, otherwise link.uid
                senderUid = chatNode.getAttribute("sender") != null
                        ? chatNode.getAttribute("sender")
                        : detail.getFirstChildByName(0, "link").getAttribute("uid");

                message = chatNode.getAttribute("message");
            }

            // Fallback: use remarks text as message body
            if (message == null) {
                CotDetail remarksNode = detail.getFirstChildByName(0, "remarks");
                if (remarksNode != null) {
                    message = remarksNode.getInnerText();
                }
            }

            // Determine receiver UID
            String receiverUid;
            if ( meta.getString("receiverUid") != null ) {
                receiverUid = meta.getString("receiverUid");
            } else {
                // Fallback: extract "to" from remarks
                assert chatNode != null;
                CotDetail remarksNode = detail.getFirstChildByName(0, "remarks");
                receiverUid = remarksNode.getAttribute("to");
            }

            // Default receiver callsign to UID, then try to resolve via ATAK contacts
            String receiverCallsign = receiverUid;
            if (receiverUid != null) {
                com.atakmap.android.contact.Contact contact =
                        com.atakmap.android.contact.Contacts
                                .getInstance()
                                .getContactByUuid(receiverUid);
                if (contact != null && contact.getName() != null) {
                    receiverCallsign = contact.getName();
                }
            }

            // Extract original message id if present (__plugin.originalId)
            String originalId = null;
            if (loraNode != null) {
                originalId = loraNode.getAttribute("originalId");
            }

            String messageId = (originalId != null)
                    ? originalId
                    : event.getUID();

            String messageType = (chatNode != null)
                    ? chatNode.getAttribute("messageType")
                    : "text";

            // Use event time if present, otherwise current time
            SimpleDateFormat sdf =
                    new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));

            String timestamp = sdf.format(
                    event.getTime() != null
                            ? new Date(event.getTime().getMilliseconds())
                            : new Date()
            );

            return new ChatMessageEntity(
                    messageId,
                    senderUid,
                    senderCallsign != null ? senderCallsign : senderUid,
                    receiverUid,
                    receiverCallsign,
                    message,
                    timestamp,
                    messageType,
                    origin,
                    event.toString()
            );
        } catch (Exception e) {
            Log.e("ChatMessageFactory", "Error parsing CoT event", e);
            return null;
        }
    }
}
