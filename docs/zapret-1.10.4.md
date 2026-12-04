# Source catalog: Zapret 1.10.4
Source: user-provided zapret(1).rar, service.bat LOCAL_VERSION=1.10.4.
22 Windows configuration files: general.bat, ALT (ALT1), ALT2 through ALT13, EXP, FAKE TLS AUTO, FAKE TLS AUTO ALT, FAKE TLS AUTO ALT2, FAKE TLS AUTO ALT3, SIMPLE FAKE, SIMPLE FAKE ALT, SIMPLE FAKE ALT2.

Android 1.3.0 provides source-inspired profiles ALT11, ALT12, ALT13, EXP; remaining Windows profiles are cataloged only. Legacy Android modes remain available. No Windows binaries or scripts are executed. Host lists are a selected subset, not a complete import. Exact DNS matches, exclusion lists, IP sets, game filters, raw TCP sequence/timestamp changes, hostfakesplit semantics, multiple fake payloads and L7 classification/cutoffs are not implemented. UDP 443 and Discord port groups remain approximate. UDP port rules use exact ports to avoid upstream network-byte-order range issues.

Source template hashes (SHA-256):
ACTIVE_DISCORD_UDP.bin 2fe18b3bd20807d36704d0b072092ee49ae84edca907a4420ab9a0f0f28fddcf
tls_clienthello_www_sferum_ru.bin e6dd8d724eecc6a7340bf64e2ebec81c60bc4e078c6f702b4b6ba9bf184180ad
tls_clienthello_sochi_park.bin ad552922acfe029521da884ea29f4bb28bb6bdcee9b1a70b46adbfd266c11d4d
stun2.bin b7c2497496039c541f7337ac8536813f0a1cf52363ab2faa5213b7816d458813 (stored, not selected by current native rules).

ALT11/12/13/EXP approximate the source differences. EXP retains a different UDP repeat count but cannot implement all experimental Windows rules. No claim of equivalent behavior or real-network success.
