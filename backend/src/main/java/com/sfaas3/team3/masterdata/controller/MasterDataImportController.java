package com.sfaas3.team3.masterdata.controller;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.common.exception.RequestValidationException;
import com.sfaas3.team3.masterdata.dto.MasterDataImportAppliedResponse;
import com.sfaas3.team3.masterdata.dto.MasterDataImportPreviewResponse;
import com.sfaas3.team3.masterdata.service.MasterDataImportService;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 기준정보 Excel 업로드 (C04, docs/api/master-data-admin.md 3.5). ADMIN만(SecurityConfig), 세션 + CSRF.
 * <ul>
 *   <li>dry_run=true: 검증만. 200 {ok, errors, warnings, sheets, current_version}</li>
 *   <li>dry_run 없음/false: 반영. If-Match: &lt;current_version&gt; 필수. 200 {version, applied_at, changed}</li>
 * </ul>
 */
@RestController
public class MasterDataImportController {

    /** If-Match: 12 또는 "12" (따옴표 있는 엔터티 태그도 받는다) */
    private static final Pattern IF_MATCH = Pattern.compile("^\\s*(\"?)(\\d{1,18})\\1\\s*$");

    private final MasterDataImportService importService;

    public MasterDataImportController(MasterDataImportService importService) {
        this.importService = importService;
    }

    @PostMapping(path = "/api/master-data/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object importWorkbook(@RequestParam(name = "dry_run", defaultValue = "false") boolean dryRun,
            @RequestPart(name = "file", required = false) MultipartFile file,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @AuthenticationPrincipal LoginUser user) throws IOException {
        byte[] bytes = read(file);
        if (dryRun) {
            return MasterDataImportPreviewResponse.from(importService.preview(bytes));
        }
        long expectedVersion = parseIfMatch(ifMatch);
        return MasterDataImportAppliedResponse.from(importService.apply(bytes, expectedVersion, user.id()));
    }

    private static byte[] read(MultipartFile file) throws IOException {
        if (file == null) {
            throw new RequestValidationException("file", "기준정보 Excel 파일(.xlsx)이 필요합니다.");
        }
        if (file.getSize() > MasterDataImportService.MAX_FILE_BYTES) {
            throw new BusinessException(ErrorCode.PAYLOAD_TOO_LARGE);
        }
        return file.getBytes();
    }

    static long parseIfMatch(String header) {
        if (header == null || header.isBlank()) {
            throw new RequestValidationException("If-Match",
                    "If-Match 헤더에 검증 응답의 current_version을 넣어야 합니다.");
        }
        Matcher m = IF_MATCH.matcher(header);
        if (!m.matches()) {
            throw new RequestValidationException("If-Match", "If-Match는 0 이상의 버전 번호여야 합니다(예: 12).");
        }
        return Long.parseLong(m.group(2));
    }
}
