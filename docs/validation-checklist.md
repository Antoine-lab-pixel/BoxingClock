# Checklist de validation

**Statut (décembre 2026) : lot `feat/timer-functional-rules` validé sur Android
téléphone physique et iOS via build Xcode sur iPhone** — règles fonctionnelles,
sons, mute/pause et UI paysage. Les cases ci-dessous restent la référence pour
une vérification exhaustive à chaque release.

## Commandes automatisées

```bash
# Android (SDK 36 et JDK 21 requis)
./gradlew testDebugUnitTest lintDebug assembleDebug

# Moteur Swift pur (Xcode/Swift requis)
swift test --package-path ios

# Build de l'app iOS (depuis ios/, scheme partagé)
xcodebuild \
  -project BoxingClock.xcodeproj \
  -scheme BoxingClock \
  -configuration Debug \
  -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO \
  build
```

La CI GitHub exécute les tests/lint Android, les tests du package Swift et le
build iOS. Une release Android taguée doit avoir un keystore de release configuré.

## Règles fonctionnelles — sur les deux plateformes

- [ ] Préparation à `0` : démarrage direct sur `WORK`, round `1` au premier tap.
- [ ] Repos à `0` : passage direct au round suivant, sans `REST 0` ni division par zéro.
- [ ] Travail à `0` : refusé dans l’UI et assaini dans les sauvegardes.
- [ ] Modification d’un réglage ou changement de preset : reset complet et annulation des alertes.
- [ ] Mute pendant une cloche, un rappel et une série de frappes : silence immédiat.
- [ ] Reset pendant une série : silence immédiat et aucune frappe ultérieure.
- [ ] Pause : les frappes à venir sont annulées ; la cloche en cours peut finir.
- [ ] Fin automatique : reset puis cloche de fin audible.
- [ ] Clapper : début à `11 s`, fin sonore attendue à `10 s`, sans doublon.
- [ ] Pause/reprise répétée : pas de gain ou de perte d’une seconde à chaque cycle.
- [ ] Rotation, petit/grand écran, police agrandie et encoche.

## Android — appareil réel

- [ ] Session complète écran verrouillé et app en arrière-plan.
- [ ] Session sous Doze avec permission d’alarmes exactes accordée.
- [ ] Même test avec permission refusée : documenter le repli inexact et ses retards.
- [ ] Notification persistante et actions pause/reprise/reset/mute.
- [ ] Processus tué puis alarme suivante : restauration sans ancienne alerte en rafale.
- [ ] Redémarrage de l’appareil : comportement documenté et absence de chrono incohérent.
- [ ] Haut-parleur, Bluetooth connecté/déconnecté en session, musique et mode ne pas déranger.
- [ ] Permission de notification refusée : le service reste utilisable et le comportement est documenté.

## iOS — iPhone réel

- [ ] Autorisation de notifications accordée puis refusée.
- [ ] Session écran verrouillé dans la fenêtre de notifications programmées.
- [ ] Retour au premier plan après plusieurs échéances : bon phase/round, sans rafale d’anciennes alertes.
- [ ] Épuisement des 64 notifications : vérifier et documenter l’absence d’alertes suivantes avant réouverture.
- [ ] Rounds infinis pendant une absence plus longue que la fenêtre : limite visible et compréhensible.
- [ ] Sons CAF, frappes à `0,3 s`, mode silencieux et Ne pas déranger.
- [ ] Processus tué puis relance : restauration du snapshot et reconstruction de la fenêtre.
- [ ] Redémarrage ou changement manuel de l’horloge : session invalidée plutôt qu’un temps faux.
- [ ] Mute/reset/changement de preset : toutes les notifications de la session sont annulées.

## Release

- [ ] Versions Android/iOS et changelogs alignés.
- [ ] APK/AAB de release signé ; aucune release publique non signée.
- [ ] Permissions Android et limites iOS relues dans les notes de version.
- [ ] Checklist appareil réelle jointe à la release, avec les limites restantes explicitement acceptées.
