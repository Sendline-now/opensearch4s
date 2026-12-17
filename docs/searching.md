# Searching

[← back to the README](../README.md) · [all guides](README.md)

`search` returns a description of the request. Nothing is sent until one of the last calls:

```scala
val books = client.index(Books)

val search = books
  .search(Books.title.matches("dune"))
  .filter(Books.inPrint.isTrue)       // narrows; does not affect the score
  .sort(Books.published.desc, Books.titleRaw.asc)
  .limit(20)
  .skip(40)

search.documents // IO[List[Book]]
search.first     // IO[Option[Book]]
search.count     // IO[Long], of everything that matches
search.run       // IO[SearchResult[Book, …]]: hits with ids, scores and cursors, the total, aggregations
search.stream    // fs2.Stream[IO, Book]
search.body      // the JSON, to look at or paste into Dev Tools
```

Without `limit`, OpenSearch returns 10 documents. `sort` replaces the previous sort, and `filter` adds to the previous
filters.

`postFilter` narrows the hits after the aggregations have been counted, which is what a page with facets needs.

`stream` needs the givens of your runtime, such as `opensearch4s.runtime.cats.CatsInstances.given`.

## Sorting

```scala
import opensearch4s.{Sort, SortMode}

search.sort(Books.price.asc)
search.sort((Books.author / Authors.country).asc.withMissingFirst)
search.sort(Books.shelf.nearestTo(GeoPoint(52.52, 13.40)))
search.sort(Books.reviews.sort(Reviews.stars.desc, SortMode.Avg))
search.sort(Sort.byScore, Books.titleRaw.asc)
search.sort(List(Books.price.asc, Books.id.asc)) // chosen at run time; an empty list does not sort
```

A text field cannot be sorted by. Sort by its keyword variant.

**`scaled_float` outside this client.** OpenSearch 2.19 and 3.10 lose documents when the first sort key is a
`scaled_float` and not everything fits one page: even the first page may be wrong, with no error. A nested `double` is
lost from a scroll in the same way. Here such a sort is
sent with a constant key before it, which avoids that, so `search.body` shows one key more than you wrote. A query of
your own, in Dev Tools or through `client.execute`, needs the same. See
[DESIGN.md](../DESIGN.md#some-sorts-have-a-constant-before-them).

## Paging

`skip` is for the first pages: OpenSearch refuses `skip + limit` over 10,000, and gets slower on the way there. To go
on from the last hit instead, use its cursor:

```scala
import opensearch4s.search.Cursor

val page = books.search(Books.inPrint.isTrue).sort(Books.published.desc, Books.id.asc).limit(50)

for
  first <- page.run
  token  = first.nextCursor.map(_.token)                         // a URL-safe string, to hand to the caller
  next  <- page.after(token.flatMap(Cursor.parse(_).toOption)).run
yield next.documents
```

The sort has to end with something unique, here the id, or documents that tie across a page boundary are lost.
A cursor holds the sort values of the last document in plain sight; it is encoded, not encrypted. It fits only the sort
it came from: with another, the search fails with `CursorMismatch`, and the caller should begin again.

`nextCursor` is `None` after an empty page, and always when the search has no `sort`. `after(None)` is the first page
again, so a loop over the pages has to end at `None` rather than pass it on.

## Streams

```scala
books.search(Books.inPrint.isTrue).batchSize(1000).stream.evalMap(book => IO.println(book.title))
```

A stream reads with a scroll, so it sees the index as it was at the start, however long it takes. The scroll is closed
when the stream ends, fails, is cancelled or stops early; see [Cancellation](runtimes.md#cancellation). `batchSize` is the size of a page, 500 unless you set it, and
`keepAlive` is how long one page may take to process, a minute unless you set it. `Sort.byIndexOrder` is the fastest
order. `streamHits` gives hits instead of documents.

## Reading a few fields

```scala
final case class Card(title: String, price: BigDecimal)

books.search.selectAs[(title: String, pages: Int)].documents // IO[List[(title: String, pages: Int)]]
books.search.selectAs[Card].stream
```

Only those fields are fetched. Each has to be a field of `Book` with the same type; an object comes whole.

## Documents that do not fit

One document that is not what the model says fails the whole page, or the stream, with `DecodingFailed`. If others write
to the index, ask for what can be read:

```scala
books.search.withDecodingErrors.stream // Either[JsonError, Book]
books.search.withRawDocuments.stream   // RawJson, as it is stored
```

## Highlighting

```scala
import opensearch4s.search.Highlight

search.highlight(Books.title, Books.notes).run.map(_.hits.map(_.highlight(Books.title))) // List[List[String]]
search.highlight(Highlight.of(Books.title).withTags("<b>", "</b>").withWholeField.escapingHtml)
```

A fragment is the document's own text with tags added. Use `escapingHtml` before putting it into a page: without it, any
markup in the document goes along.

## Totals

OpenSearch stops counting at 10,000. `result.total`, an `Option[Total]`, says whether it `isExact`. `countingAll` counts to the end, and
`withoutTotal` does not count, which is faster, and leaves `total` empty.

## Partial answers

When some shards fail, are not there or run out of time, OpenSearch can answer with what the others found. Here that is
an `OpenSearchError.PartialResults`, from a search, a count, a stream, `updateAll` and `deleteAll` alike.
`allowPartialResults` accepts such an answer and sets `result.isPartial`. When every shard refuses the request, the fault
is in the request, and the error is `InvalidRequest`.

## Anything else

`withRaw` adds any other key to the request, and `raw` holds the parts of the answer that have no field of their own:

```scala
import opensearch4s.json.RawJson

search
  .withRaw("collapse", RawJson("""{"field":"author.name"}"""))
  .withRaw("suggest", RawJson("""{"spelling":{"text":"duen","term":{"field":"title"}}}"""))
  .withRaw("timeout", RawJson(""""500ms""""))
  .run
  .map(result => (result.raw("suggest"), result.hits.map(_.raw("fields"))))
```

The keys that the search writes itself, such as `size`, are refused.
