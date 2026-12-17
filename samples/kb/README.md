# Sample policy documents

These are the rules of the **Northbridge Coaching Institute**, which does not exist. I invented the institute, its people, fees, dates and rules for this project. Any similarity to a real institute is a coincidence, and nothing here is advice about a real one.

| Document | What it answers |
|---|---|
| [fees-and-refunds.md](../../backend/src/main/resources/demo/kb/fees-and-refunds.md) | Course fees, instalments, late fee, receipts, refunds |
| [admissions.md](../../backend/src/main/resources/demo/kb/admissions.md) | Who can join, documents, deadlines, joining late |
| [timetable-and-batch-changes.md](../../backend/src/main/resources/demo/kb/timetable-and-batch-changes.md) | Batch timings, changing a batch, cancelled classes, recordings |
| [hostel.md](../../backend/src/main/resources/demo/kb/hostel.md) | Rooms, fees, curfew, room changes, repairs |
| [exams-and-results.md](../../backend/src/main/resources/demo/kb/exams-and-results.md) | Tests, hall tickets, results, re-checks, retests |
| [it-and-accounts.md](../../backend/src/main/resources/demo/kb/it-and-accounts.md) | Portal login, passwords, Wi-Fi, ID cards, tablets |
| [scholarships.md](../../backend/src/main/resources/demo/kb/scholarships.md) | Merit, need-based and sibling discounts |
| [code-of-conduct.md](../../backend/src/main/resources/demo/kb/code-of-conduct.md) | Attendance, phones, ragging, complaints |

The documents themselves live in `backend/src/main/resources/demo/kb/`, which is where the links above point. They are application resources rather than loose samples, because the `demo` profile uploads them into the knowledge base when it fills an empty database, and only files inside the backend's resources are in the jar and in the container image. This file stays here as the index to them.

They are the content of the helpdesk's knowledge base: an admin uploads documents like these, each is split into chunks and embedded, and answers are drafted from them with the source of every statement. The tickets of the `demo` profile are about the same institute and follow the same rules. Their times count back from the day the demo data is created, so a "last date" in a ticket doesn't have to be one of the dates in these documents.
