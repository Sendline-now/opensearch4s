package opensearch4s.benchmarks.sdk;

import java.time.Instant;
import java.util.List;

public record JavaProduct(
    String id,
    String title,
    String description,
    double price,
    int stock,
    boolean inStock,
    List<String> tags,
    JavaMaker maker,
    List<Integer> ratings,
    Instant releasedAt) {}
