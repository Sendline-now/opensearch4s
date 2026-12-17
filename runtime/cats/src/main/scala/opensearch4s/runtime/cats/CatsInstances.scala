package opensearch4s.runtime.cats

trait CatsInstances extends AsyncToEffectInstance, AsyncToBridgeInstance

object CatsInstances extends CatsInstances
