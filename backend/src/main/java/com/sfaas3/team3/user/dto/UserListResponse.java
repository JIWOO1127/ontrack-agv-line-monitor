package com.sfaas3.team3.user.dto;

import com.sfaas3.team3.user.service.UserService.UserSummaryPage;
import java.util.List;

/** GET /api/admin/users 응답. page는 0부터. */
public record UserListResponse(List<UserListItemResponse> items, int page, int size, long totalElements,
        long totalPages) {

    public static UserListResponse from(UserSummaryPage page) {
        return new UserListResponse(page.items().stream().map(UserListItemResponse::from).toList(),
                page.page(), page.size(), page.totalElements(), page.totalPages());
    }
}
