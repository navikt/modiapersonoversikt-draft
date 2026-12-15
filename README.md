# Kladding for modiapersonoversikt
En tjeneste for å ta vare på kladd for modiapersonoversikt.

## Flyt

Se https://confluence.adeo.no/spaces/TFO/pages/385074211/Arkitektur

## Søk etter kladder

Send konteksten som JSON, uten fødselsnummer i URL-en:

```http
POST /api/draft/search
Content-Type: application/json

{"context":{"fnr":"<fnr>"},"exact":true}
```

`context` må være et objekt med strengverdier. `exact` er `true` som standard og
krever at hele konteksten er lik. Med `exact: false` holder det at kladden
inneholder de oppgitte feltene og verdiene. Med `exact: false` og tom kontekst
(`{}`) får du alle kladdene til den innloggede brukeren. Svaret er en liste med
kladder, eller `[]` hvis ingen passer. Ugyldig JSON eller ugyldige felt gir `400`.

`GET /api/draft` virker som før under overgangen. Bytt til POST slik:

1. Bytt frontend til `POST /api/draft/search` i en egen endring. Sjekk at proxyen
   videresender body, og at verken proxyen eller tracing logger body.
2. Følg med på kall og feil per rutemal og status, uten personopplysninger.
3. Fjern GET i en egen endring når ingen klienter bruker den.

Hvis frontend rulles tilbake til GET, havner fødselsnummeret i URL-en igjen.

## Kjøre lokal
`LocalRun.kt` inneholder main-metode for kjøring lokalt
`LocalRunNoSecurity.kt` inneholder main-metode for kjøring lokalt med sikkerhet skrudd av

## Henvendelser
Spørsmål knyttet til koden eller prosjektet kan rettes mot:

[Team Personoversikt](https://github.com/navikt/info-team-personoversikt)
