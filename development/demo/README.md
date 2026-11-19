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

## Output

`development/demo/out/` is ignored by git. The build writes `sepal.db` there,
and the shifted copy of the import with the loader's `loaded.json` beside it.
