# Stillday visual system

Goal: identify the next activity, its type and its time without reading paragraphs. Keep the existing quiet character across Pixel 7 layouts, larger text and all light/dark themes.

<p>
  <img src="screenshots/today-paper.png" alt="Today showing the current class, room and meal" width="240" />
  <img src="screenshots/ux-calendar-types.png" alt="Study, classes, projects, meals and prayer with distinct icons and muted colors" width="240" />
  <img src="screenshots/weekly-wednesday-lunch.png" alt="Wednesday lunch skipped every week" width="240" />
</p>

All preview records and prayer times are synthetic, entered into the real app for screenshots. They are examples rather than a local prayer timetable.

Use one shared visual vocabulary throughout Today, Calendar, University, Projects, Life and the agenda widget:

- Study: muted sage, book icon.
- Prayer: muted violet, moon icon.
- Classes and labs: muted blue, school/science icons.
- Projects: warm amber, project icon.
- Meals: soft clay, dining icon.
- Deadlines: muted rust, flag icon.
- Everyday activities and rest: neutral surfaces, routine/coffee icons.

Category colors are functional identifiers requested by the user. They extend the design-first skill's single-accent example; surfaces stay neutral, saturated fills are avoided, and colors are always paired with icons and visible labels.

Hierarchy: time or status first, activity title second, one short supporting line third. Today puts two cards first: current or next class with its room, and current or next meal with its menu. A filled blue class card and warm meal surface mark those two priorities. Day plan holds the timeline and meal overrides, Study holds reviews and exam focus, and Tasks holds routines, lab work and deadlines. Calendar is the full-day view. The design pass used [Unslop by Damir Sokolovsky](https://github.com/heydamir/unslop).

Cards share leading category icons, subtle tinted surfaces, rounded corners and strong titles. Use badges for category, duration and state; progress bars for completion. Keep tap targets at least 48 dp, allow text wrapping, and maintain readable text contrast in every theme. Display dates as 10 Aug, 2026.

Weekly meals: choose the weekday, then use each meal's Eat/Skip switch. Wednesday lunch can recur as skipped while other days keep their meals. Dated overrides, including Eat as usual, take priority. Skipped meals remain visibly marked in the menu and reserve no time in the day planner.

Validation: core tests for meal precedence, persistence/migration tests, UI interaction tests, palette contrast checks and real 1080 × 2400 Pixel 7 screenshots in Paper and Charcoal, plus larger text.

## Ops

Ops uses a muted teal with a briefcase icon. Each row leads with a date tile: the day over the month, or an approximate date's name over its year ("Fall" over "2027"). The tile is rust within a week, teal within three weeks, and neutral after that. Next comes the title, one supporting line, and a quiet status line, with how far off the date is on the right. Rows sit in cards grouped by This week, Next 2 weeks, then by month or approximate date. Later groups show five rows until expanded.

## Experiments and notification choices

Experiment-based labs lead with Experiments. A detail page groups the scheduled date/time/room/attendance link separately from prework and report cards. Work lists both kinds independently, with deadlines and visible submitted states; completed submissions use sage or neutral styling. Previous chapter history remains reachable without competing with the main experiment list.

Notification choices have their own page under Settings. Each category has one enable switch and one sound action, using the current theme's restrained surfaces. The sound dialog offers Silent, Default and the native ringtone picker. This keeps system-level audio controls in Android while making each app category easy to scan.

## Deleting

Every record you add can be deleted from its edit form, and records with their own page also have a quiet red **Delete …** button at the bottom. Before anything is deleted, a confirmation names the record and counts what goes with it, for example "and its 2 milestones and 5 TODOs", plus anything loosened instead: experiments whose class slot is deleted become unscheduled, and a chosen work slot goes back to automatic planning. **Keep** is always the safe choice. A deleted record's page closes in every tab, on this device and on the other once it syncs. Topics, exercises and problems can still be archived first; an archived item can be restored or deleted for good.
