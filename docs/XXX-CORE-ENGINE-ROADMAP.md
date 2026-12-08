# XXX-CORE Engine — roadmap technique

## Objectif

Construire un moteur Android indépendant de ThroneCore, avec VMess comme premier
protocole cible et Android 12 comme première cible de validation.

## Règles de validation

Une interface TUN établie n'est pas une connexion VPN fonctionnelle.
Le statut connecté ne pourra être publié qu'après validation du chemin complet :
paquet application -> TUN -> routeur -> transport VMess -> serveur, puis réponse
serveur -> transport -> routeur -> TUN -> application.

Chaque étape doit avoir des compteurs et des erreurs explicites. Les tests de
compilation ne remplacent pas les tests sur appareil Android.

## Étapes

1. **Socle TUN Android** — configuration validée, cycle de vie du descripteur,
   routes IPv4/IPv6, MTU et DNS. En cours.
2. **Datapath IP** — boucle de lecture/écriture TUN, parsing IPv4/IPv6, gestion
   des erreurs et tests unitaires. Aucun trafic ne doit être annoncé avant cela.
3. **Transport** — sockets protégées via VpnService.protect(), gestion réseau,
   TCP et TLS.
4. **VMess** — handshake, authentification, chiffrement et flux bidirectionnel,
   avec vecteurs de tests de protocole.
5. **DNS et routage** — résolution, prévention des boucles, IPv4/IPv6 et tests
   Android 12.
6. **Intégration UI** — bascule contrôlée vers XXX-CORE Engine uniquement après
   tests de bout en bout.
7. **Autres protocoles** — Trojan, Shadowsocks et Hysteria après validation VMess.

## Limites du premier commit

- Le composant TUN est isolé dans le package `engine`.
- FrankVpnService et le moteur ThroneCore existant ne sont pas modifiés.
- La dépendance ThroneCore reste temporairement nécessaire à l'application
  actuelle et à sa compilation.
- Aucun trafic utilisateur n'est encore relayé par XXX-CORE Engine.
- Aucun état « connecté » ne doit être dérivé de la seule création du TUN.


## Architecture correction — Xray and Android TUN boundary

Xray-core is the protocol/proxy core; it does not consume Android's raw TUN
file descriptor merely because an environment variable is set. The Android
service must own the TUN descriptor and a separate, tested packet bridge must
forward IP traffic to a local SOCKS inbound exposed by Xray. The Xray gomobile
wrapper therefore starts from JSON configuration only; it does not accept or
claim ownership of a TUN FD.

The former Hev adapter is not retained: its AAR is not present in the repository
and the Kotlin adapter cannot compile without that library. A replacement
packet bridge must be selected, licensed, built for the supported ABIs, and
validated before the TUN can be connected to Xray. Until bidirectional packet
tests pass, the app must not report the VPN as connected.
