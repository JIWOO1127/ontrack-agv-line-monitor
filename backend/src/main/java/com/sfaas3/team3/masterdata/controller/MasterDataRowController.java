package com.sfaas3.team3.masterdata.controller;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.masterdata.dto.MasterDataRowDeletedResponse;
import com.sfaas3.team3.masterdata.service.MasterDataRowService;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 기준정보 행 삭제 (master-data-admin.md 3.3·4장). ADMIN만(SecurityConfig), 세션 + CSRF.
 * 지금 여는 시트는 equipment·agvs. If-Match: &lt;지금 버전&gt; 필수(형식은 Excel 반영과 같다).
 */
@RestController
public class MasterDataRowController {

    private final MasterDataRowService rowService;

    public MasterDataRowController(MasterDataRowService rowService) {
        this.rowService = rowService;
    }

    @DeleteMapping("/api/master-data/{sheet}/rows/{id}")
    public MasterDataRowDeletedResponse delete(@PathVariable String sheet, @PathVariable String id,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @AuthenticationPrincipal LoginUser user) {
        long expectedVersion = MasterDataImportController.parseIfMatch(ifMatch);
        return MasterDataRowDeletedResponse.from(rowService.delete(sheet, id, expectedVersion, user.id()));
    }
}
