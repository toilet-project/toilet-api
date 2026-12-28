package com.example.toiletapi.announcement;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/announcements")
public class AnnouncementController {
    private final AnnouncementService service;
    private final AnnouncementViews views = new AnnouncementViews();

    public AnnouncementController(AnnouncementService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<List<AnnouncementService.Summary>> recent(@RequestParam MultiValueMap<String, String> params) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                service.recent(AnnouncementSearch.recentSize(params), AnnouncementSearch.language(params)));
    }

    @GetMapping("/search")
    public ResponseEntity<AnnouncementService.Page> search(@RequestParam MultiValueMap<String, String> params) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.search(AnnouncementSearch.parse(params)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<AnnouncementService.Detail> detail(@PathVariable long id,
            @RequestParam MultiValueMap<String, String> params) {
        if (params.keySet().stream().anyMatch(name -> !"locale".equals(name))) {
            throw new IllegalArgumentException("공지 언어만 지정해 주세요.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                service.published(id, AnnouncementSearch.language(params)));
    }

    @PostMapping(value = "/{id}/views", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> recordView(@PathVariable long id, HttpServletRequest request) throws IOException {
        views.record(request, id, service);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
