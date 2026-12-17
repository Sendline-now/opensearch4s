package opensearch4s.it

final class RuntimesItSpec extends RuntimeItSpec:

  locally {
    import cats.effect.IO
    import cats.effect.unsafe.implicits.global

    import opensearch4s.cats.CatsStream
    import opensearch4s.cats.CatsInstances.given

    behaves[IO, CatsStream[IO]]("cats-effect")([A] => (fa: IO[A]) => fa.unsafeRunSync(), _.compile.toList, fs2.Stream.emits(_))
  }

  locally {
    import zio.{Runtime, Task, Unsafe}

    import opensearch4s.zio.ZioStream
    import opensearch4s.zio.ZioInstances.given

    behaves[Task, ZioStream]("ZIO")(
      [A] => (fa: Task[A]) => Unsafe.unsafely(Runtime.default.unsafe.run(fa).getOrThrow()),
      _.runCollect.map(_.toList),
      zio.stream.ZStream.fromIterable(_),
    )
  }

  locally {
    import rapid.Task

    import opensearch4s.rapid.RapidStream
    import opensearch4s.rapid.RapidInstances.given

    behaves[Task, RapidStream]("rapid")([A] => (fa: Task[A]) => fa.sync(), _.toList, rapid.Stream.emits(_))
  }
