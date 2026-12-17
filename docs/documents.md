# Documents

[← back to the README](../README.md) · [all guides](README.md)

```scala
val books = client.index(Books)

books.get("1")                    // IO[Option[Book]]
books.getMany(List("1", "2"))     // IO[Map[String, Book]], the missing ones left out
books.save(dune)                  // creates or replaces it, under its own id
books.insert(dune)                // fails with VersionConflict if the id is taken
books.delete("1")                 // IO[Boolean], false when it was not there
```

The ids `""`, `"."` and `".."` are refused with an `IllegalArgumentException`: they disappear from a URL, and a `DELETE`
of such a document could reach the index instead.

A write answers with a `Written`: the id, the outcome (`Created`, `Updated`, `Unchanged`…) and the new version.

## When a write becomes visible

`books.withRefresh(Refresh.WaitFor)` gives an index whose writes return once searches can see them. `Refresh.Immediate`
forces a refresh instead, which is for tests. `books.refresh` refreshes by hand.

`withRouting(key)`, `withTimeout(duration)`, `withPipeline(name)`, which sends the saved documents through an ingest
pipeline, and [`requiringAlias`](indexes.md#creating-and-changing) work the same way: each gives a new handle and leaves
the old one alone.

## Updates

```scala
import opensearch4s.{Script, Update}

val change = Update.of[Book]
  .set(_.price, BigDecimal("12.50"))
  .set(_.author.country, Some("US"))
  .unset(_.notes)
  .increment(_.pages, 2)
  .append(_.tags, "reprint")
  .remove(_.tags, "rare")

books.update("1", change)         // fails with DocumentMissing if there is none
books.upsert(dune, change)        // saves dune when it is missing, changes it when it is there
books.updateAll(Books.inPrint.isFalse, change)
books.deleteAll(Books.tags === "draft")
```

* `set` replaces the value, objects and maps included. OpenSearch's partial document would merge them and keep the old
  keys.
* Only plain values being set are sent as a partial document. Anything else becomes one Painless script, whose source
  depends on the fields and not on the values, so OpenSearch compiles it once.
* `Update.script(Script("ctx._source.pages += params.by").param("by", 3))` runs a script of your own. Pass values as
  parameters rather than splicing them into the source.
* An update is retried by the server up to three times if another write gets in between, and then fails with
  `VersionConflict`. Nothing was changed, so it is safe to send again. Where many write to the same document, a counter
  for example, raise it: `books.withConflictRetries(20)`.
* `increment` counts in the type of the field. A sum that does not fit it fails with `InvalidRequest` and changes
  nothing.
* `updateAll` and `deleteAll` stop at such a conflict, or at a document that cannot be written, and fail with
  `ByQueryFailed`. What they did before it stays done, and `error.result` counts it. They are never sent again by the
  client, so nothing is incremented twice. After a `Timeout` the server goes on with them, so give them a long
  `withTimeout`.

## Changing what nobody else has changed

```scala
for
  read <- books.getVersioned("1")
  _    <- read.fold(IO.unit)(found => books.replace(found.map(_.copy(inPrint = false))).void)
yield ()
```

`replace` fails with `VersionConflict` when the document has changed since it was read. Read it again and decide again.
`update` and `delete` take the version you expect as well:

```scala
books.getVersioned("1").flatMap(_.traverse_(found => books.delete("1", found.version)))
```

Search hits have versions too, after `search.withVersions`.

## Copies of another store

When the documents come from a database, and perhaps out of order, give each the version it has there. OpenSearch then
refuses an older one with `VersionConflict`, which means there is nothing to do:

```scala
import opensearch4s.BulkCommand

books.saveVersion(dune, version = 42)
books.deleteVersion("1", version = 43)
books.attemptBulk(List(BulkCommand.SaveVersion(dune, 42), BulkCommand.DeleteVersion("2", 7)))
```

Keep to these for such an index. A plain `save` or `update` counts the version up by itself.

## Bulk writes

```scala
books.saveAll(List(dune, emma))
books.bulk(List(BulkCommand.Insert(dune), BulkCommand.Update("2", change), BulkCommand.Delete("3")))
books.saveStream(fs2.Stream.emits(List(dune, emma)), chunkSize = 1000) // a bulk per 1000 documents; IO[Long]
```

* The commands of a bulk succeed or fail one by one. `bulk` fails with `BulkFailed` if any did, after doing the
  others. `attemptBulk` returns a `BulkResult` with `written` and `failures`, each in order and with its `position` in
  your list. That is how to tell which id the server gave to which document of a `KeylessIndex`.
* Commands that a busy node refused with 429 are sent again, as often as the
  [retry policy](connecting.md#nodes-and-retries) allows, and no others are.
* A bulk larger than `maxBulkBytes`, 8 MB by default, goes as several requests, one after another. A single document
  larger than that is sent alone. If a later one fails as a whole, say with a `Timeout`, you get a `BulkInterrupted`
  with the results of the earlier ones. A command that is in neither list had no answer: it may have been done.
* `saveAll` holds your whole list in memory. `saveStream` holds one chunk, and fails with `SaveStreamFailed`, which says
  how many documents had been saved.
