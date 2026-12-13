# Offline place names

Selects includes modified [GeoNames](https://www.geonames.org/) place data under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

The bundled index contains selected town names, coordinates, populations, country codes and administrative names, sorted and compressed for offline use. It was downloaded on 21 October 2026. See `app/src/main/assets/PLACES-LICENSE.txt` for dataset sources and `scripts/build_places.py` to reproduce the index.

Town centers are approximate geographic context, not municipal boundaries. Uncertain matches retain date labels. The app makes no geocoding requests and sends no photo coordinates or images to GeoNames or another provider.

# Map outlines

Country and state outlines on the trip map are simplified from [Natural Earth](https://www.naturalearthdata.com) (public domain), using its India boundary edition for countries. See `scripts/build_map.py` to reproduce `app/src/main/assets/map.bin`.

# Typefaces

The app uses the same typefaces as the Selects website, bundled unmodified under the [SIL Open Font License 1.1](https://openfontlicense.org):

- [Funnel Display](https://github.com/Dicotype/Funnel), Copyright 2024 The Funnel Project Authors: `app/src/main/res/font/funnel_display.ttf`, license in `app/src/main/assets/FUNNEL-DISPLAY-OFL.txt`.
- [Bricolage Grotesque](https://github.com/ateliertriay/bricolage), Copyright 2022 The Bricolage Grotesque Project Authors: `app/src/main/res/font/bricolage_grotesque.ttf`, license in `app/src/main/assets/BRICOLAGE-GROTESQUE-OFL.txt`.

# Focus and exposure measuring

The way focus, shake and exposure are measured (`Focus.kt`, `Look.kt`) comes from [Pelli Instant](https://github.com/Synapsr/Pelli-Instant), Copyright (c) 2026 Synapsr, under the MIT License: see `third_party/pelli-instant/LICENSE`.
