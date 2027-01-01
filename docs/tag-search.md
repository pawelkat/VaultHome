# Tag search

Tapping a tag in a rendered or raw note, the notes browser, or a search result opens vault search and adds that tag as a
filter chip. Each chip can be removed with its x. Tapping an already active filter does nothing.

- Filters belong to the current search and are kept in memory only. Opening a search result keeps them, so another tag
  from that note can be added. **Clear all** removes the tag filters. **New search**, the search field's clear button,
  or replaying a search from history starts a new search without filters.
- Multiple filters use **AND**: a note must match every selected tag.
- Tags come from YAML frontmatter `tags:` and inline `#tag` occurrences in the current vault files. Markdown headings,
  code blocks and inline code are ignored.
- Matching is case-insensitive. A nested tag such as `#date/2026-12-20` matches that tag (or a deeper child).
  A parent filter also matches descendants separated by `/`: `#date` matches `#date` and `#date/2026-12-20`, but neither
  `#dates` nor `#date-other`. A child filter does not match a note carrying only the parent.
- With no search text, the selected tags list all matching notes from the vault, newest first; no embedding model is
  needed. With search text, tag filtering happens before the result limit is applied.
- The saved shortcut chips (journal and reminder by default) remain available as suggestions below the active filters.
