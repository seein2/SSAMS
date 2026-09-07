package com.ssams.content.web;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.content.application.NoticeImageService;
import com.ssams.content.application.NoticeNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
public class NoticeImageController {

    private final NoticeImageService imageService;

    public NoticeImageController(NoticeImageService imageService) {
        this.imageService = imageService;
    }

    @GetMapping("/notice-images/{noticeId}/{imageId}")
    ResponseEntity<byte[]> image(
            @PathVariable long noticeId,
            @PathVariable String imageId,
            @RequestParam(required = false) Long childId,
            @AuthenticationPrincipal SsamsPrincipal principal,
            HttpServletRequest request
    ) {
        var file = imageService.read(principal == null ? null : principal.getUserId(),
                childId, noticeId, imageId);
        return ResponseEntity.ok().headers(headers())
                .contentType(MediaType.parseMediaType(file.format()))
                .contentLength(file.bytes().length)
                .body("HEAD".equals(request.getMethod()) ? null : file.bytes());
    }

    @ExceptionHandler({NoticeNotFoundException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Void> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).headers(headers()).build();
    }

    private static HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl("private, no-store, max-age=0");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        return headers;
    }
}
