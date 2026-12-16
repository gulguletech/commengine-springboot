package com.commengine.service;

import com.commengine.entity.AudioRoom;
import com.commengine.repository.AudioRoomAdminRepository;
import com.commengine.repository.AudioRoomBlockRepository;
import org.springframework.stereotype.Component;

/**
 * Who may do what in an audio room.
 * <ul>
 *   <li>Host: everything.</li>
 *   <li>Room admin: every host power (seats, invites, kicks, join requests, room settings, PK)
 *       EXCEPT ending/closing the room, adding/removing admins, and removing the host or another admin.</li>
 * </ul>
 */
@Component
public class RoomPermissions {

    private final AudioRoomAdminRepository admins;
    private final AudioRoomBlockRepository blocks;

    public RoomPermissions(AudioRoomAdminRepository admins, AudioRoomBlockRepository blocks) {
        this.admins = admins;
        this.blocks = blocks;
    }

    /** Blacklisted from this room by the host / an admin: may not join it again. */
    public boolean isBlocked(String roomId, String userId) {
        return userId != null && blocks.existsByRoomIdAndUserId(roomId, userId);
    }

    public boolean isHost(AudioRoom room, String userId) {
        return room.getHost() != null && room.getHost().getId().equals(userId);
    }

    public boolean isAdmin(String roomId, String userId) {
        return userId != null && admins.existsByRoomIdAndUserId(roomId, userId);
    }

    /** Host or admin: may use the host's powers. */
    public boolean isManager(AudioRoom room, String userId) {
        return isHost(room, userId) || isAdmin(room.getId(), userId);
    }

    /**
     * Can {@code actorId} take {@code targetId} off a seat / out of the room?
     * Nobody can touch the host; only the host can remove an admin; admins can remove everyone else.
     */
    public boolean canRemove(AudioRoom room, String actorId, String targetId) {
        if (targetId == null || isHost(room, targetId)) return false;
        if (isHost(room, actorId)) return true;
        return isAdmin(room.getId(), actorId) && !isAdmin(room.getId(), targetId);
    }
}
