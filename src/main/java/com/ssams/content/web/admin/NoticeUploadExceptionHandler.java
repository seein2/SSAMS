package com.ssams.content.web.admin;

import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

@ControllerAdvice
public class NoticeUploadExceptionHandler {

    @ExceptionHandler(MultipartException.class)
    String invalidUpload(
            MultipartException exception,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        boolean tooLarge = exception instanceof MaxUploadSizeExceededException;
        response.setStatus(tooLarge
                ? HttpStatus.CONTENT_TOO_LARGE.value()
                : HttpStatus.BAD_REQUEST.value());
        model.addAttribute("noticeUploadTooLarge", tooLarge);
        return "content/admin/upload-error";
    }
}
