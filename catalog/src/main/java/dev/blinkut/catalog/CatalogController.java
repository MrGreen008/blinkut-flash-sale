package dev.blinkut.catalog;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@SecurityRequirement(name = "client")
class CatalogController {
    private final JdbcTemplate db;

    CatalogController(JdbcTemplate db) {
        this.db = db;
    }

    record Product(String product_id, int available) {}

    @GetMapping("/api/stores/{storeId}/products")
    List<Product> products(@PathVariable String storeId) {
        return db.query("SELECT product_id, available FROM products WHERE store_id=? ORDER BY product_id",
                (rs, row) -> new Product(rs.getString(1), rs.getInt(2)), storeId);
    }
}
