# AI Engine SPI

`ai-module` owns the `ChatProvider` interface and model routing.
`ConfigurableModelRouter` checks the requested capability first. When it has
a primary provider, the plan contains that target followed by configured
fallbacks in order. A model name is optional. Without a primary, the router
uses a configured default or throws `AiCapabilityUnavailable`.

A routing plan is insufficient evidence of a working implementation. The
default distribution has no chat adapter. A missing provider must not return
generated text, a completed proposal or a paid success. Test doubles stay in
the test source set.

Use `ConfigurableModelRouterTest` for routing, `ChatDispatchTest` for dispatch
and `AiGatewayServiceTest` for the gateway. Tenant key administration and
Vault migration are separate from inference. See the
[developer guide](zh/ai-gateway-architecture.md).
