package opensearch4s.runtime.zio

trait ZioInstances extends TaskToEffectInstance, TaskToBridgeInstance

object ZioInstances extends ZioInstances
