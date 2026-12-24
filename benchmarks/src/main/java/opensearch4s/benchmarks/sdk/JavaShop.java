package opensearch4s.benchmarks.sdk;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.hc.core5.http.HttpHost;
import org.opensearch.client.json.jackson.JacksonJsonpMapper;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.transport.OpenSearchTransport;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;

public final class JavaShop {
  public static final ObjectMapper MAPPER =
      new ObjectMapper().registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private final OpenSearchTransport transport;
  private final OpenSearchClient client;

  public JavaShop(String host, int port) {
    transport =
        ApacheHttpClient5TransportBuilder.builder(new HttpHost("http", host, port))
            .setMapper(new JacksonJsonpMapper(MAPPER))
            .setHttpClientConfigCallback(http -> http.disableContentCompression())
            .build();
    client = new OpenSearchClient(transport);
  }

  public JavaProduct get(String id) throws IOException {
    return client.get(g -> g.index("products").id(id), JavaProduct.class).source();
  }

  public List<JavaProduct> search(int limit) throws IOException {
    Query title = Query.of(q -> q.match(m -> m.field("title").query(FieldValue.of("keyboard"))));
    Query inStock = Query.of(q -> q.term(t -> t.field("inStock").value(FieldValue.of(true))));
    return client
        .search(
            s -> s.index("products").size(limit).query(q -> q.bool(b -> b.must(title).filter(inStock))),
            JavaProduct.class)
        .hits()
        .hits()
        .stream()
        .map(hit -> hit.source())
        .toList();
  }

  public double averages() throws IOException {
    return client
        .search(
            s ->
                s.index("products")
                    .size(0)
                    .aggregations(
                        "tags",
                        a ->
                            a.terms(t -> t.field("tags").size(50))
                                .aggregations("average", inner -> inner.avg(avg -> avg.field("price")))),
            JavaProduct.class)
        .aggregations()
        .get("tags")
        .sterms()
        .buckets()
        .array()
        .stream()
        .mapToDouble(bucket -> bucket.docCount() + bucket.aggregations().get("average").avg().value())
        .sum();
  }

  public long save(JavaProduct product) throws IOException {
    return client.index(i -> i.index("written").id(product.id()).document(product)).version();
  }

  public long saveAll(List<JavaProduct> products) throws IOException {
    return client
        .bulk(
            b -> {
              products.forEach(
                  product ->
                      b.operations(o -> o.index(i -> i.index("written").id(product.id()).document(product))));
              return b;
            })
        .items()
        .stream()
        .filter(item -> item.error() == null)
        .count();
  }

  public long update(String id, double price) throws IOException {
    return client
        .update(u -> u.index("products").id(id).doc(Map.of("price", price)), JavaProduct.class)
        .version();
  }

  public void close() throws IOException {
    transport.close();
  }
}
