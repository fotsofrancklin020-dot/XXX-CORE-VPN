# Audit d'intégration VMess — Xray-core Android

Date de l'audit : 2026-12-08.

## Décision technique provisoire

Xray-core fournit désormais un inbound TUN Android natif. Il sait consommer le
descripteur fourni par Android `VpnService` via la variable d'environnement
`xray.tun.fd` (alias `XRAY_TUN_FD`). Cela permet d'éviter le détour
TUN -> Hev -> SOCKS5 local -> Xray : le chemin cible est directement
`Android VpnService TUN -> Xray TUN inbound -> VMess outbound`.

Sources auditées :
- Xray-core `proxy/tun/README.md` :
  https://github.com/XTLS/Xray-core/blob/676eaf66f8f0/proxy/tun/README.md
- Implémentation Android `proxy/tun/tun_android.go` :
  https://github.com/XTLS/Xray-core/blob/676eaf66f8f0/proxy/tun/tun_android.go
- Handler TUN et routage `proxy/tun/handler.go` :
  https://github.com/XTLS/Xray-core/blob/676eaf66f8f0/proxy/tun/handler.go
- Wrapper Android :
  https://github.com/2dust/AndroidLibXrayLite/tree/v26.12.2

## Version et compatibilité de compilation

- Wrapper audité : AndroidLibXrayLite `v26.12.2`.
- Xray-core embarqué : `v1.260327.1-0.20261109052709-676eaf66f8f0`.
- Son workflow officiel utilise `gomobile bind -androidapi 24`.
- La cible Android 12 (API 31) est donc au-dessus du minimum déclaré par ce
  processus de compilation. Cela ne remplace pas un test sur appareil.
- AAR publié : environ 62 MB ; vérifier les ABI contenues avant de le réutiliser
  tel quel dans l'APK ARM64.

## Contrat TUN Android confirmé dans le code

1. Android crée le TUN avec `VpnService.Builder.establish()`.
2. Le service garde le `ParcelFileDescriptor` ouvert pendant toute la session.
3. Le wrapper transmet le descripteur à `StartLoop(configJson, tunFd)`.
4. Le wrapper définit `xray.tun.fd`.
5. Le code Android Xray met le FD en non-bloquant, duplique le FD avec
   `F_DUPFD_CLOEXEC` et lit/écrit sur le duplicata. Le FD original reste détenu
   par l'application.
6. L'inbound TUN Xray traite IPv4/IPv6, TCP/UDP et distribue les connexions aux
   outbounds configurés. Les compteurs inbound uplink/downlink sont disponibles
   si les statistiques correspondantes sont activées.

## Prévention des boucles réseau — exigence bloquante

Sur Android, l'implémentation TUN Xray ne choisit pas automatiquement
l'interface de sortie. Le champ `autoOutboundsInterface` doit recevoir le nom
réel de l'interface réseau physique active (ex. nom obtenu via
`ConnectivityManager.getLinkProperties(activeNetwork).interfaceName`).

Le code Xray Android :
- refuse une interface de sortie vide ;
- vérifie que l'interface choisie n'est pas le TUN ;
- lie les sockets sortantes à cette interface via `SO_BINDTODEVICE`.

Le service devra donc :
- obtenir et valider l'interface réseau sous-jacente avant de démarrer Xray ;
- ne jamais utiliser le nom de l'interface TUN comme sortie ;
- écouter les changements de réseau et redémarrer proprement Xray avec la
  nouvelle interface si nécessaire ;
- refuser le démarrage si l'interface physique ne peut pas être identifiée ou
  liée, plutôt que risquer une boucle.

Cette approche native évite de dépendre d'un hook `VpnService.protect()`
exposé par le wrapper, mais la liaison `SO_BINDTODEVICE` doit encore être
validée sur Android 12 réel.

## Configuration cible

- Inbound : `protocol: "tun"`, tag stable `xxx-tun`, MTU et passerelles
  cohérentes avec le TUN Android.
- Outbound initial : VMess avec paramètres validés (serveur, port, UUID,
  sécurité, transport, TLS/SNI/ALPN selon profil).
- Routes et DNS système : installés par `VpnService.Builder`, pas par les
  fonctions de routage Linux de Xray.
- `autoSystemRoutingTable` et `autoSystemDnsToGateway` ne doivent pas être
  activés pour ce chemin Android sans preuve spécifique : Android gère déjà
  les routes et DNS de l'interface VPN.

## Licence et intégration

- Xray-core : MPL-2.0.
- AndroidLibXrayLite : LGPL-3.0.
- Toute redistribution du wrapper doit inclure les notices et licences
  requises, préserver les possibilités de remplacement/relinkage prévues par
  la LGPL et auditer les licences des dépendances transitives.
- Ne pas embarquer l'AAR publié avant vérification de son contenu ABI et de la
  provenance/reproductibilité de l'artefact. Préférer une compilation épinglée
  depuis les sources dans GitHub Actions.

## État

Audit de code et de documentation terminé ; aucune intégration runtime ni test
sur appareil Android n'a encore été effectué. ThroneCore reste temporairement
présent pour ne pas casser l'application avant le basculement validé.
