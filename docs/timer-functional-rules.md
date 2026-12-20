# Règles fonctionnelles du timer

Ce document fixe les décisions retenues pour la branche `feat/timer-functional-rules`.
Il décrit le comportement cible, implémenté et validé sur appareil (Android sur
téléphone physique, iOS via build Xcode sur iPhone) ; les tests unitaires du
moteur couvrent les deux plateformes.

## Durées et phases

- La préparation et le repos acceptent `0` seconde. Une phase à zéro est sautée
  immédiatement.
- Le travail est obligatoire et doit valoir au moins `1` seconde.
- Les valeurs négatives sont invalides. Les valeurs lues depuis une sauvegarde
  sont assainies avant utilisation.
- Avec une préparation à zéro, l’état initial est `WORK`, avec le round `0`
  jusqu’au premier démarrage. Au premier démarrage, le round passe à `1` et la
  cloche de début de round est émise selon les réglages.
- Avec un repos à zéro, le round suivant commence immédiatement après le
  round de travail.

## Reset et réglages

- Toute modification d’un réglage ou tout changement de preset réinitialise la
  session, même si le timer était en cours.
- Un reset utilisateur arrête le chrono, remet l’état initial et coupe
  immédiatement tous les sons.
- La fin automatique d’une session effectue aussi un reset, mais joue ensuite
  la cloche de fin afin qu’elle ne soit pas coupée par ce reset.

## Sons

- Le mute coupe immédiatement les sons en cours et annule les alertes à venir.
- Hypothèse retenue pour la pause : les cloches à venir sont annulées, tandis
  que la cloche déjà en cours peut terminer sa résonance.
- Le clapper est volontairement déclenché à `11` secondes restantes : son
  fichier sonore se termine à `10` secondes. Ce décalage est intentionnel et
  doit rester identique sur Android et iOS.
- Hypothèse à valider pour un repos à zéro : la séquence de fin de round marque
  aussi le début immédiat du round suivant ; une seconde séquence de début
  n’est pas empilée au-dessus de la première.

## Arrière-plan — politique retenue et limites

L’objectif reste que le chrono et les alertes continuent écran verrouillé et app
en arrière-plan. Le `ViewModel` et le `Timer` SwiftUI ne suffisent pas à le
garantir.

### Android

Le code prévoit un service foreground, une notification persistante, des alarmes
pour la prochaine transition ou le prochain rappel, un wake lock pendant les
sons et une restauration du snapshot après une mort du processus. Un redémarrage
ou une correction d’horloge significative invalide le snapshot. Les alarmes
exactes nécessitent la permission système ; sans elle, le repli est inexact et
la précision sous Doze n’est pas garantie. La validation sur appareil reste
nécessaire.

### iOS — alertes glissantes choisies

- Au maximum **64 notifications locales en attente** sont programmées. Chaque
  frappe de cloche consomme un emplacement.
- La liste est reconstruite lors des événements et au retour au premier plan.
- **Elle n’est pas rechargée pendant que l’app reste en arrière-plan.** Une fois
  la fenêtre épuisée, les alertes suivantes ne sont pas garanties avant le
  retour de l’app. Les rounds infinis ne peuvent donc pas être couverts
  indéfiniment en une seule absence.
- L’émission n’est pas garantie à la milliseconde et dépend des permissions,
  du mode silencieux, de Ne pas déranger et de la charge système.
- Le chrono est recalculé à partir des échéances monotones au retour. Les
  alertes manquées ne sont pas rejouées en rafale : une cue dont le retard
  dépasse la tolérance est supprimée, pas rejouée en retard. Les cloches
  (début, fin de round, fin de session) tolèrent 3 secondes de retard afin
  qu'une livraison imprécise en arrière-plan sonne quand même ; les rappels
  courts (clapper, trente secondes) restent limités à 1 seconde. La même
  règle s'applique sur Android et iOS.
- Les sons CAF sont copiés dans `Library/Sounds` lorsque nécessaire ; le son
  système est utilisé en repli. Les frappes rapides et le rendu réel doivent
  être validés sur iPhone.
- Le snapshot survit à une mort du processus. Un redémarrage ou une
  discontinuité d’horloge invalide la session plutôt que de fausser le chrono.

Les alarmes et notifications planifiées sont annulées lors d’un reset, d’un
mute ou d’un changement de réglages. L’implémentation est écrite, mais sa
validation sur appareils réels reste à faire.

## Checklist de validation du lot 1

- [ ] `0` est accepté pour la préparation et le repos, mais refusé pour le travail.
- [ ] Une préparation à zéro affiche `WORK` et démarre au round `1` au premier tap.
- [ ] Un repos à zéro passe directement au round suivant sans image `REST 0`.
- [ ] Modifier un réglage ou changer de preset pendant une session réinitialise
  l’état et coupe les alertes en attente.
- [ ] Le mute coupe une cloche et un rappel déjà en cours, ainsi que les frappes
  programmées.
- [ ] La cloche de fin automatique reste audible après le reset de fin de session.
- [ ] Le clapper conserve son décalage volontaire de `11 s` vers `10 s`.
- [ ] Les mêmes cas sont vérifiés sur Android et iOS, puis sur appareil verrouillé
  et en arrière-plan avec l’implémentation des lots 3 à 5.
