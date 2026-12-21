package dev.blinkut.catalog;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@SecurityRequirement(name = "client")
class CatalogController {
    private final CatalogReads reads;

    CatalogController(CatalogReads reads) {
        this.reads = reads;
    }

    @GetMapping("/api/stores/{storeId}/products")
    List<CatalogReads.Product> products(@PathVariable String storeId) {
        return reads.products(storeId);
    }
}
