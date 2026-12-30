package opensearch4s.it

final class OxItSpec extends RuntimeItSpec:

  locally {
    import ox.supervised
    import ox.flow.Flow

    import opensearch4s.runtime.ox.{Direct, DirectFlow}
    import opensearch4s.runtime.ox.OxInstances.given

    behaves[Direct, DirectFlow]("ox")([A] => (fa: Direct[A]) => supervised(fa), _.runToList(), Flow.fromIterable(_))
  }
