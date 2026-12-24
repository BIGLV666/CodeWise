package com.example.servicequiznest.vo;

import com.example.servicequiznest.enums.GroupType;

public record GroupVO(
    Long groupId,
    String groupName,
    String groupDescription,
    Long ownerId,
    GroupType groupType,
    Long memberCount,
    String ownerNickName,
    String ownerAvatarUrl
) {
}
