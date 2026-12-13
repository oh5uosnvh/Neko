# Juicity for rev24

Base: [dyhkwong/sing-juicity v0.0.3](https://github.com/dyhkwong/sing-juicity/tree/b96f8f7e7d75bc7235490355e71237f752473c9c), GPL-3.0-or-later. Module checksum `h1:nm+dIlN9DlapXjajXdI7DxoCjrqtF4GRySLqQhwuqDk=`. Source module zip SHA-256 `7c681c85d89d4c814e65c6ccca7c3c027cb355f14d98ebee5c0472de54b39fd6`.

The v0.0.4 and v0.0.5 tags still hardwire BBR. The selection in exclavenetwork/sing-juicity v0.3.1 targets quic-go v0.61. This fork adds the three choices to the v0.0.3 client and service using the existing senders in sing-quic v0.5.2 and the rev24 quic-go API. An omitted option keeps the upstream BBR parameters. See LICENSE and the original copyright notices.
