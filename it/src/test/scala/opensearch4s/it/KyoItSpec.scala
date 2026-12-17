package opensearch4s.it

final class KyoItSpec extends RuntimeItSpec:

  locally {
    import kyo.{AllowUnsafe, Duration, KyoApp, Sync}

    import opensearch4s.runtime.kyo.{KIO, KStream}

    import opensearch4s.runtime.kyo.KyoInstances.given

    given AllowUnsafe = AllowUnsafe.embrace.danger

    behaves[KIO, KStream]("kyo")(
      [A] => (fa: KIO[A]) => Sync.Unsafe.evalOrThrow(KyoApp.runAndBlock(Duration.Infinity)(fa)),
      _.run.map(_.toList),
      kyo.Stream.init(_),
    )
  }
