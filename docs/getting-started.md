# Getting started

[← back to the README](../README.md) · [all guides](README.md)

Add the module of your runtime. It brings `opensearch4s-core` and `opensearch4s-json` with it:

```scala
libraryDependencies += "now.sendline" %% "opensearch4s-zio" % "1.1.0" // or -cats, -kyo, -rapid, -ox
```

For a server to try it on:

```bash
docker run --rm -p 127.0.0.1:9200:9200 -e discovery.type=single-node -e DISABLE_SECURITY_PLUGIN=true opensearchproject/opensearch:3.10.1
```

## The model and the index

This part is the same on every runtime:

```scala
import opensearch4s.Index
import opensearch4s.json.JsonCodec

final case class Note(id: Long, text: String, tags: List[String]) derives JsonCodec

object Notes extends Index[Note, Long]("notes", _.id):
  val text = field.text(_.text)
  val tags = field.keyword(_.tags)
```

* `derives JsonCodec` reads and writes the document. See [JSON codecs](json.md).
* `Index[Note, Long]("notes", _.id)` names the index and says which value is the document's `_id`.
* Each `val` declares a field: how OpenSearch indexes it, and so what you can ask about it. See
  [Index definitions](indexes.md).

## cats-effect

The [quick start](../README.md#quick-start) in the README is the whole program.

## ZIO

```scala
object ZioMain extends zio.ZIOAppDefault:
  import opensearch4s.ClientSettings
  import opensearch4s.runtime.zio.OpenSearchClientResource

  def run =
    zio.ZIO.scoped {
      for
        client <- OpenSearchClientResource(ClientSettings.of("http://localhost:9200"))
        notes   = client.index(Notes)
        _      <- notes.createIfAbsent
        _      <- notes.save(Note(1, "buy milk", List("home")))
        _      <- notes.refresh
        found  <- notes.search(Notes.text.matches("milk")).documents
        _      <- zio.Console.printLine(found)
      yield ()
    }
```

`OpenSearchClientResource.layer(settings)` gives the same client as a `ZLayer`.

## Kyo

```scala
object KyoMain extends kyo.KyoApp:
  import opensearch4s.ClientSettings
  import opensearch4s.runtime.kyo.OpenSearchClientResource

  run {
    for
      client <- OpenSearchClientResource(ClientSettings.of("http://localhost:9200"))
      notes   = client.index(Notes)
      _      <- notes.createIfAbsent
      _      <- notes.save(Note(1, "buy milk", List("home")))
      _      <- notes.refresh
      found  <- notes.search(Notes.text.matches("milk")).documents
      _      <- kyo.Console.printLine(found.toString)
    yield ()
  }
```

## rapid

```scala
object RapidMain extends rapid.RapidApp:
  import opensearch4s.ClientSettings
  import opensearch4s.runtime.rapid.OpenSearchClientResource

  def run(args: List[String]): rapid.Task[Unit] =
    OpenSearchClientResource(ClientSettings.of("http://localhost:9200")) { client =>
      val notes = client.index(Notes)

      for
        _     <- notes.createIfAbsent
        _     <- notes.save(Note(1, "buy milk", List("home")))
        _     <- notes.refresh
        found <- notes.search(Notes.text.matches("milk")).documents
        _     <- rapid.Task(println(found))
      yield ()
    }
```

## ox

```scala
object OxMain extends ox.OxApp.Simple:
  import ox.Ox

  import opensearch4s.ClientSettings
  import opensearch4s.runtime.ox.OpenSearchClientResource

  def run(using Ox): Unit =
    val client = OpenSearchClientResource(ClientSettings.of("http://localhost:9200"))
    val notes  = client.index(Notes)

    val _ = notes.createIfAbsent
    val _ = notes.save(Note(1, "buy milk", List("home")))
    notes.refresh
    println(notes.search(Notes.text.matches("milk")).documents)
```

## A document is not searchable at once

OpenSearch makes new documents visible to searches on a refresh, by default once a second. `get` sees a document
immediately; a search may not. In a test, or where a user expects to find what they just saved, ask the write to wait:

```scala
import opensearch4s.Refresh

client.index(Notes).withRefresh(Refresh.WaitFor) // every write through this index waits for the next refresh
```
