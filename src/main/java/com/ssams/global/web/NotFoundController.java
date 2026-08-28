package com.ssams.global.web;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseStatus;

@Controller
public final class NotFoundController {

    @RequestMapping(
            value = "/not-found",
            method = {RequestMethod.GET, RequestMethod.HEAD}
    )
    @ResponseStatus(HttpStatus.NOT_FOUND)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        return "error/404";
    }
}
