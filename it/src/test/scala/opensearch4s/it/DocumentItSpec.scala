package opensearch4s.it

import java.time.LocalDate

import fs2.Stream
import cats.effect.IO

import opensearch4s.results.WriteOutcome
import opensearch4s.json.{JsonCodec, RawJson}
import opensearch4s.Catalogue.{Product, Products}
import opensearch4s.http.{HttpMethod, HttpRequest}
import opensearch4s.runtime.cats.OpenSearchClientResource
import opensearch4s.it.Shelf.{display, loud, mouse, quiet}
import opensearch4s.{BulkCommand, Index, KeylessIndex, OpenSearchError, Sku, UnmappedFields, Update}

import opensearch4s.runtime.cats.CatsInstances.given

object DocumentItSpec:
  final case class Line(text: String, day: LocalDate) derives JsonCodec

  object Lines extends KeylessIndex[Line]("lines"):
    val text = field.text(_.text)
    val day  = field.date(_.day)

  final case class Note(id: String, raw: RawJson) derives JsonCodec

  object Notes extends Index[Note, String]("notes", _.id):
    override def unmappedFields: UnmappedFields = UnmappedFields.Ignored

final class DocumentItSpec extends OpenSearchItSpec:
  import DocumentItSpec.*

  "A document" should {

    "come back from the server as it was saved" in {
      withIndex(Products) { index =>
        for
          written <- index.save(quiet)
          again   <- index.save(quiet)
          read    <- index.get(quiet.id)
          missing <- index.get(mouse.id)
        yield
          (written.outcome, again.outcome) shouldBe (WriteOutcome.Created, WriteOutcome.Updated)
          written.id shouldBe quiet.id.toString
          read shouldBe Some(quiet)
          missing shouldBe None
      }
    }

    "be told from a missing index when it is missing" in {
      client.index(Products).named(freshName()).get(quiet.id).attempt.asserting(_.left.toOption.get shouldBe an[OpenSearchError.IndexNotFound])
    }

    "be read together with others, the missing ones left out" in {
      withIndex(Products) { index =>
        index.saveAll(List(quiet, loud)) >> index.getMany(List(loud.id, quiet.id, mouse.id)).asserting(_ shouldBe Map(quiet.id -> quiet, loud.id -> loud))
      }
    }

    "be inserted only where none has its id" in {
      withIndex(Products) { index =>
        (index.insert(quiet) >> index.insert(quiet).attempt).asserting(_.left.toOption.get shouldBe an[OpenSearchError.VersionConflict])
      }
    }

    "be replaced only if nobody changed it since it was read" in {
      withIndex(Products) { index =>
        for
          _        <- index.save(quiet)
          read     <- index.getVersioned(quiet.id).map(_.get)
          replaced <- index.replace(read.map(_.copy(stockCount = 4)))
          stale    <- index.replace(read.map(_.copy(stockCount = 3))).attempt
          kept     <- index.get(quiet.id)
        yield
          replaced.outcome shouldBe WriteOutcome.Updated
          stale.left.toOption.get shouldBe an[OpenSearchError.VersionConflict]
          kept.map(_.stockCount) shouldBe Some(4)
      }
    }

    "be changed and deleted only in the version expected" in {
      withIndex(Products) { index =>
        val sold = Update.of[Product].increment(_.stockCount, -1)

        for
          first   <- index.save(quiet).map(_.version.get)
          second  <- index.update(quiet.id, sold, first).map(_.version.get)
          stale   <- index.update(quiet.id, sold, first).attempt
          kept    <- index.delete(quiet.id, first).attempt
          left    <- index.get(quiet.id)
          deleted <- index.delete(quiet.id, second)
        yield
          List(stale, kept).foreach(_.left.toOption.get shouldBe an[OpenSearchError.VersionConflict])
          left.map(_.stockCount) shouldBe Some(quiet.stockCount - 1)
          deleted shouldBe true
      }
    }

    "keep the version of another store, and refuse an older one" in {
      withIndex(Products) { index =>
        val newer = quiet.copy(stockCount = 9)

        for
          _       <- index.saveVersion(newer, 20)
          older   <- index.saveVersion(quiet, 10).attempt
          kept    <- index.get(quiet.id)
          bulk    <- index.attemptBulk(List(BulkCommand.SaveVersion(quiet, 20), BulkCommand.SaveVersion(loud, 5)))
          early   <- index.deleteVersion(quiet.id, 15).attempt
          deleted <- index.deleteVersion(quiet.id, 21)
        yield
          older.left.toOption.get shouldBe an[OpenSearchError.VersionConflict]
          kept shouldBe Some(newer)
          bulk.failures.map(failure => (failure.position, failure.error.status)) shouldBe Vector((0, 409))
          early.left.toOption.get shouldBe an[OpenSearchError.VersionConflict]
          deleted shouldBe true
      }
    }

    "go through the pipeline it is written with" in {
      val name     = freshName()
      val pipeline = RawJson("""{"processors":[{"set":{"field":"title","value":"stamped"}}]}""")

      val steps = withIndex(Products) { index =>
        for
          _      <- client.execute(HttpRequest(HttpMethod.Put, "_ingest", "pipeline", name).withBody(pipeline))
          _      <- index.withPipeline(name).save(quiet)
          _      <- index.withPipeline(name).saveAll(List(loud))
          stored <- index.getMany(List(quiet.id, loud.id))
          absent <- index.withPipeline(freshName()).save(quiet).attempt
        yield
          stored.values.map(_.title).toSet shouldBe Set("stamped")
          absent.left.toOption.get shouldBe an[OpenSearchError.InvalidRequest]
      }

      steps.guarantee(client.execute(HttpRequest(HttpMethod.Delete, "_ingest", "pipeline", name)).void)
    }

    "be deleted once" in {
      withIndex(Products) { index =>
        (index.save(quiet) >> IO.both(index.delete(mouse.id), index.delete(quiet.id)).flatMap(done => index.count.map((done, _))))
          .asserting(_ shouldBe ((false, true), 0L))
      }
    }

    "get its id from the server in an index without keys" in {
      withIndex(Lines) { index =>
        val line = Line("started", LocalDate.of(2026, 1, 2))

        for
          first  <- index.save(line)
          second <- index.save(line)
          read   <- index.get(first.id)
          many   <- index.saveAll(List(line, line)).flatMap(_ => index.count)
        yield
          first.id should not be second.id
          read shouldBe Some(line)
          many shouldBe 4
      }
    }
  }

  "A bulk" should {

    "carry every kind of command" in {
      withIndex(Products) { index =>
        for
          _      <- index.saveAll(List(quiet, loud))
          result <- index.bulk(
                      List(
                        BulkCommand.Save(quiet.copy(stockCount = 9)),
                        BulkCommand.Insert(mouse),
                        BulkCommand.Update(quiet.id, Update.of[Product].increment(_.stockCount, 1)),
                        BulkCommand.Upsert(display, Update.of[Product].set(_.stockCount, 0)),
                        BulkCommand.Delete(loud.id),
                      )
                    )
          left   <- index.getMany(Shelf.all.map(_.id))
        yield
          (result.created, result.updated, result.deleted) shouldBe (2, 2, 1)
          left shouldBe Map(quiet.id -> quiet.copy(stockCount = 10), mouse.id -> mouse, display.id -> display)
      }
    }

    "say which commands failed and keep the others" in {
      withIndex(Products) { index =>
        val commands = List(BulkCommand.Insert(quiet), BulkCommand.Insert(quiet), BulkCommand.Insert(loud))

        for
          result <- index.attemptBulk(commands)
          raised <- index.bulk(commands).attempt
          stored <- index.count
        yield
          result.failures.map(failure => (failure.position, failure.error.status)) shouldBe Vector((1, 409))
          raised.left.toOption.get shouldBe an[OpenSearchError.BulkFailed]
          stored shouldBe 2
      }
    }

    "never take a part of a document for a command" in {
      withIndex(Lines) { other =>
        withIndex(Notes) { index =>
          val line = Line("victim", LocalDate.of(2026, 1, 2))

          for
            victim <- other.save(line).map(_.id)
            raw     = RawJson(s"""[\n{"delete":{"_index":"${other.name}","_id":"$victim"}},\n{"index":{"_id":"evil"}},\n{"x":1}]""")
            result <- index.saveAll(List(Note("1", raw)))
            kept   <- other.get(victim)
            read   <- index.get("1")
            count  <- index.count
          yield
            result.created shouldBe 1
            kept shouldBe Some(line)
            read.map(_.raw.as[List[RawJson]].size) shouldBe Some(3)
            count shouldBe 1
        }
      }
    }

    "tell which id the server gave to which document, also when it goes in parts" in {
      val parts = OpenSearchClientResource[IO](OpenSearchServer.settings.withMaxBulkBytes(1000))

      withIndex(Lines) { index =>
        parts.use { small =>
          val lines = List.tabulate(100)(number => Line(s"line $number", LocalDate.of(2026, 1, 2)))

          for
            result <- small.index(Lines).named(index.name).saveAll(lines)
            read   <- index.getMany(result.written.map(_.id))
          yield
            result.written.map(_.position) shouldBe Vector.range(0, 100)
            result.written.map(done => read(done.id)) shouldBe lines.toVector
        }
      }
    }

    "take a stream of any length" in {
      withIndex(Products) { index =>
        val many = Stream.range(0, 2500).map(number => mouse.copy(id = Shelf.id(number.toLong), sku = Sku(s"MS-$number"))).covary[IO]
        index.saveStream(many, chunkSize = 400).flatMap(saved => index.count.map((saved, _))).asserting(_ shouldBe (2500L, 2500L))
      }
    }
  }
