package com.sfaas3.team3.user.dto;

import com.sfaas3.team3.user.service.UserService.UserSummaryPage;
import java.util.List;

/** GET /api/users 응답. 계약(interface.md §4) 목록 형식 {"items":[...],"total":n}. total은 전체 OPERATOR 수. */
public record UserListResponse(List<UserListItemResponse> items, long total) {

    public static UserListResponse from(UserSummaryPage page) {
        return new UserListResponse(page.items().stream().map(UserListItemResponse::from).toList(),
                page.totalElements());
    }
}
