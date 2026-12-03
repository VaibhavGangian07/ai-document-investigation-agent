package com.northwind.investigator.document;

import com.northwind.investigator.document.DocumentQueryService.DocumentDetail;
import com.northwind.investigator.document.DocumentQueryService.DocumentSummary;
import com.northwind.investigator.security.CurrentCaller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final DocumentQueryService service;
    private final CurrentCaller caller;

    public DocumentController(DocumentQueryService service, CurrentCaller caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping
    public List<DocumentSummary> list() {
        return service.list(caller.accessScope());
    }

    @GetMapping("/{id}")
    public DocumentDetail get(@PathVariable String id) {
        return service.get(id, caller.accessScope());
    }
}
