# ide-template - generation from templates

Renders templates into a project's files. This page is for the author of a **model template**: one that
generates from a model file (`.model`, `.report`, `.form`, `.glue`, `.mapping`). A project can bring its
own, for example for a document, a test or a configuration file per entity.

## The descriptor

A template is a published `template.json` and the files it renders. Its id is the path of the descriptor,
written with `.js` or `.json`: `probe/tpl/template.js` reads `/probe/tpl/template.json`.

```json
{
    "name": "Entity notes",
    "description": "One text file per entity",
    "model": "entity",
    "sources": [
        {
            "location": "/probe/tpl/note.txt.template",
            "action": "generate",
            "collection": "models",
            "rename": "gen/notes/{{name}}.txt",
            "engine": "velocity"
        }
    ],
    "parameters": []
}
```

- `model` - required: the preparation of the model the sources are rendered from (below). A template
  without it, or with an unknown one, is refused with the list of the known ones.
- `sources[].action` - `generate` renders the file, `copy` writes it unchanged.
- `sources[].engine` - `velocity`, `mustache` (the default) or `javascript`, where that engine is
  deployed. `rename`, the path of the generated file, is always Mustache.
- `sources[].collection` - renders the source once per element of the collection instead of once.
- `sources[].overwrite` - `false` keeps a non-blank file the project already has.

## Running it

- Once: `POST /services/ide/generate/model/{workspace}/{project}?path=probe.model` with
  `{"template": "probe/tpl/template.js", "parameters": {}}`. The template is read as published. The
  generation first clears the `gen/<folder>` folders it writes into, so give the template a folder of its
  own, such as `gen/notes`, and it records the template in `probe.model.gen`.
- With every Generate of an intent: list it under `further` of the recipe of the model file it reads -
  `model`, `glue`, `form` or `report` - in `<intent>.settings`:

  ```json
  {
      "generation": {
          "model": {
              "templateId": "template-application-ui-harmonia-java/template/template.js",
              "parameters": { "tablePrefix": "", "dataSource": "DefaultDB" },
              "further": [ { "templateId": "probe/tpl/template.js", "parameters": {} } ]
          }
      }
  }
  ```

  Further templates run after all the recipes, in order. A project's own templates are published with the
  code the recipes generate, so a change to one is picked up by the next Generate. They may write
  into the folders the recipes generated, which are not cleared for them; a file of the same path is
  replaced. Each one's outcome is an entry of `codeGenerations` with `"further": true`; one that fails
  is reported and the rest is kept.

## What a template can read

**The names in this section are the contract. Everything else in the graph - the many derived attributes the
shipped templates read - is internal and subject to change in any release.** The shipped templates under
`components/template` show what it holds.

Every preparation has the request's own parameters and:

| Name | Value |
| --- | --- |
| `projectName`, `workspaceName` | where the model file is |
| `filePath` | the project-relative path of the model file, `probe.model` |
| `fileName`, `genFolderName` | the same without the extension, `probe` |
| `templateId` | the template's id |

An attribute the model does not set is absent. Numbers in the model are decimal numbers (`20.0`), while many
attributes of a `.model` are strings (`"true"`, `"20"`), as the file has them.

| `model` | Reads | A source without a `collection` sees | Collections |
| --- | --- | --- | --- |
| `entity` | `.model` | `models`, all the entities | below |
| `entity-java` | `.model` | the same, with each calculated-field formula checked and rewritten for `Calc` - a model with one that is not arithmetic is refused | below |
| `application` | `.model` | the same as `entity-java`, plus the attributes of the generated application's shell (`appTitle`, `appDescription`, `appIcon`, ...) - subject to change | below |
| `report` | `.report` | the keys of the report: `name`, `columns`, `parameters`, `conditions`, `query`, ... | none |
| `form` | `.form` | the keys of the form: `form`, `code`, `metadata`, ... | none |
| `glue` | `.glue` | nothing of the glue: name a collection | the lists of the `.glue` file, such as `triggers`, `setters`, `notifications` - the attributes of their elements are subject to change |
| `mapping` | `.mapping` | the mapping compiled to Java expressions - subject to change | none |
| `mapping-source` | `.mapping` | `mapping`, the text of the file | none |

A source of `entity`, `entity-java` or `application` that names a collection is rendered once per entity of it, with
the entity's attributes at the top level:

| Collection | Entities |
| --- | --- |
| `models` | all but reports and filters |
| `daoModels`, `apiModels` | all but projections of another model's entities |
| `reportModels` | the reports |
| `uiSettingModels` | the settings |

The entity's attributes are those of the `.model` file. The ones to rely on:

| On | Names |
| --- | --- |
| an entity | `name`, `dataName` (the table), `type`, `layoutType`, `perspectiveName`, `properties` |
| a property | `name`, `dataName` (the column), `dataType` (the SQL type), `dataLength`, `dataPrimaryKey` (a real boolean), `relationshipEntityName` |

`javaGenFolderName` is `genFolderName` as a Java package name, for a template that writes Java next to
the generated classes; `mapping-source` and `form` do not set it.
