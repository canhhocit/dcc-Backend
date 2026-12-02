package com.dcc.common.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Forwards React Router SPA routes to {@code /index.html} when the frontend bundle
 * is packaged inside {@code classpath:/static/} for single-binary Windows distribution.
 */
@Controller
public class SpaForwardController {

    @GetMapping({
            "/login",
            "/servers",
            "/services",
            "/cicd",
            "/cloud-apps",
            "/argocd",
            "/docker",
            "/containers",
            "/images",
            "/logs",
            "/audit",
            "/settings"
    })
    public String forwardSpa() {
        return "forward:/index.html";
    }
}
