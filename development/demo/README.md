# Demo garden

Builds the database behind the public demo: a fictional garden, loaded through
the same import every other garden uses.

```
clojure -M:dev:demo build --out development/demo/out [--today YYYY-MM-DD] [--data-dir DIR]
```

Run it inside the dev shell, which supplies the SpatiaLite extension. The build
downloads the WFO Plant List, about 35 MB, so it needs the network.

It also needs an S3-compatible object store with a bucket named `sepal-media`.
Any store works, for example MinIO or Garage. Point the build at it with the
variables a garden reads, set for the build command only:

- `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY`: a key that can read and
  write the bucket.
- `AWS_S3_ENDPOINT`: the store's URL, such as `http://localhost:9000`.
- `AWS_REGION`: the region the store expects, such as `us-east-1`.

The client puts the bucket in the hostname, so the store must answer requests
for `sepal-media.<endpoint host>`: set `MINIO_DOMAIN` for MinIO, or
`root_domain` for Garage. The build sends a checksum only when an operation
requires one. A Sepal instance you start on the result uses the SDK's default
checksums, so if the store rejects them, set
`AWS_REQUEST_CHECKSUM_CALCULATION=when_required` for that instance too.

## What it does

1. Refuses an `--out` that already holds `sepal.db`, or whose `import/` is the
   dataset's own.
2. Creates `sepal.db` with the current schema and imports the plant list.
3. Copies the dataset's `import/` to `out/import/`, moving every date by the
   days from the dataset's anchor day to the day before the build.
4. Creates the account visitors sign in with, `demo@sepal.app`, password
   `sepaldemo`. It is a shared admin, so no visitor can change its password,
   email or role and shut the others out.
5. Loads `out/import/` as that account. Any failed record stops the build.
6. Checks that every photo `photos.edn` lists is at `_demo-media/` in the
   `sepal-media` bucket with the size it records, and stops naming any that
   are missing or a different size.
7. Adds what the import format cannot carry, from `enrich.edn`: photos, hybrid
   parentage, propagations and what they produced, and archived locations.
   Each photo's object is copied to `demo/` in the bucket, the key prefix of a
   garden whose slug is `demo`.
8. Removes the import's own activity entry, marks setup complete, and compacts
   the file.

## Freezing

```
clojure -M:dev:demo freeze --out development/demo/out [--data-dir DIR]
```

Writes `out/demo-snapshot.zip` from the built `sepal.db`, leaving the database
untouched. The zip holds `sepal.db` and `manifest.edn`, and no photos. The
manifest names the slug, media bucket and key prefix, the database's schema
version, the UTC day of the freeze, and the `photos.edn` entries (`:file`) that
a media row uses, so whoever restores the snapshot knows which objects to copy
from `_demo-media/` to `demo/`. Freezing fails on a
media row whose key is not under `demo/` or whose file `photos.edn` lacks.

## The dataset

`--data-dir` defaults to `development/demo/data`. A dataset directory holds:

- `dataset.edn`: `{:anchor-date "YYYY-MM-DD"}`, the day the history is
  written to end on.
- `import/`: one JSON file per table, in the format `doc/import-format.md`
  describes.
- `enrich.edn`: the photos, parentage, propagations and archived locations
  `demo.enrich` adds after the load. Its times are written against the anchor
  day and shifted like the rest.
- `photos.edn`: each photo's file name, size, SHA-256 and media type. No image
  is committed: each was uploaded once, by hand, to `_demo-media/` in the
  `sepal-media` bucket.

The build shifts its dates by whole days, so times of day are kept as written.
The history ends the day before the build, so an event late on the anchor day
is never later than the build itself.
`demo.dates/date-fields` lists every field it moves. A date anywhere else would
stay put while the rest of the history moved, so
`demo.dates-test/test-every-date-in-the-dataset-is-shifted` fails on one.

`test-fixture/` is a small dataset the tests build from.

## The garden

`data/` is Arroyo Verde Botanic Garden, an invented garden in Belize with a
strong orchid collection. Its people, suppliers and records are fictional; its
taxa are real names from the WFO Plant List, referenced by `wfo` id. It holds
about a hundred accessions from 2009 onward, their plants and moves through the
nursery, the old lath house and the Orchid House, observations from staff and a
volunteer, and the activity history those people left.

Forty accessions come from four collecting trips, which give the map its
points:

| Trip | Region | Collector's numbers |
|---|---|---|
| March 2019 | Toledo, Belize | ALP 212–241 |
| November 2021 | Alta Verapaz, Guatemala | TR 1046–1081 |
| June 2023 | Atlántida, Honduras | EC 88–109 |
| April 2025 | Mountain Pine Ridge, Cayo, Belize | ALP 489–512 |

The history ends on the anchor day in `dataset.edn`. A few observations fall
due in the fortnight before it, so a fresh build has a short overdue list.

The users sign in with `example.org` addresses. Their passwords are in
`data/import/user.json`; the demo itself only ever uses `demo@sepal.app`.

To change the garden, edit the files under `data/import/`, then rebuild:

```
rm -rf development/demo/out
clojure -M:dev:demo build --out development/demo/out
```

Keep every date in a field `demo.dates/date-fields` lists, and never start free
text with a date: the build would not shift it, and
`demo.dates-test/test-every-date-in-the-dataset-is-shifted` fails on it.

## Output

`development/demo/out/` is ignored by git. The build writes `sepal.db` there,
and the shifted copy of the import with the loader's `loaded.json` beside it.

To see the photos, start an instance on the database with the media bucket
`sepal-media` and the key prefix `demo/` (`MEDIA_UPLOAD_BUCKET` and
`MEDIA_KEY_PREFIX`).
