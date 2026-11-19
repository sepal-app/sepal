# Demo garden

Builds the database behind the public demo: a fictional garden, loaded through
the same import every other garden uses.

```
clojure -M:dev:demo build --out development/demo/out [--today YYYY-MM-DD] [--data-dir DIR]
```

Run it inside the dev shell, which supplies the SpatiaLite extension. The build
downloads the WFO Plant List, about 35 MB, so it needs the network.

## What it does

1. Refuses an `--out` that already holds `sepal.db`, or whose `import/` is the
   dataset's own.
2. Creates `sepal.db` with the current schema and imports the plant list.
3. Copies the dataset's `import/` to `out/import/`, moving every date by the
   days from the dataset's anchor day to the day before the build.
4. Creates the account visitors sign in with, `demo@sepal.app`, password
   `sepaldemo`.
5. Loads `out/import/` as that account. Any failed record stops the build.
6. Removes the import's own activity entry, marks setup complete, and compacts
   the file.

## The dataset

`--data-dir` defaults to `development/demo/data`. A dataset directory holds:

- `dataset.edn`: `{:anchor-date "YYYY-MM-DD"}`, the day the history is
  written to end on.
- `import/`: one JSON file per table, in the format `doc/import-format.md`
  describes.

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
