# Roadmap

[← back to the README](README.md)

What `opensearch4s` does not do yet, and what to do meanwhile. `Query.raw`, `Agg.raw`, `search.withRaw` and
`client.execute` reach all of it.

| | Why it is not here yet | Meanwhile |
| --- | --- | --- |
| **Suggesters, `completion` and `search_as_you_type` fields** | request, response and mapping formats of their own | [`matchesPhrasePrefix`](docs/queries.md#text) on a variant without stemming, or `search.withRaw("suggest", …)` with a `field.raw` |
| **Typed `collapse`, `timeout`, `terminate_after`, excludes in `_source`** | | `search.withRaw` |
| **Hybrid search and search pipelines** | still changing from one OpenSearch release to the next | `nearest` inside a `bool`, or `client.execute` |
| **Point in time and sliced reads** | streams use a scroll, which both supported versions have; see [DESIGN.md](DESIGN.md#streams-read-with-a-scroll) | `stream`, or pages with a cursor |
| **Pipeline aggregations** | they refer to other aggregations by path, which needs a typed form | `Agg.raw` |
| **`match_bool_prefix`, flags of `simple_query_string`** | | `Query.raw` |
| **`composite`, `filters` and `reverse_nested`; `missing`, `include` and `exclude` of `terms`** | | `Agg.raw` |
| **`inner_hits`** | which nested documents matched | `Query.raw`, then `hit.raw("inner_hits")` |
| **`_msearch`, `_reindex`, and changes by query as background tasks** | | several searches at once; `saveStream(search.stream)`; a long `withTimeout`; `client.execute` |
| **Typed analysis settings** | dozens of analysers, tokenizers and filters | `withAnalysis(RawJson(…))` |
| **Fields of sealed traits, and parts of an object in `selectAs`** | each case has fields of its own; a part needs a codec of its own | [`field.raw`](docs/indexes.md#sealed-traits); select the whole object |
| **Request compression** | | a proxy |
| **Node discovery** | does not work behind most load balancers, or on AWS | name the nodes |

If you need one of these, open an issue and say what for.
