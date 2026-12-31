# Decision: `shared/` decides when the delivery time of a report is known

**Status:** Decided

An iPhone reads its clock just before each POST of a report. It keeps that time
only when the operator answers this POST with status 201 and a receipt that
passes verification. Status 200 means that the operator already had the report,
so the time of the first delivery is not known. The same is true for a receipt
that a later lookup finds.

Two rules moved to `shared/`: whether a POST establishes the send time, and
whether a screen may show a stored time. A report that stopped, is not accepted
or has no stored receipt shows no delivery time.

The stored field stays in each app. The two apps keep different records, the iOS
file does not change, and iOS stores fractions of a second that a conversion
could change. For the same reason the rules answer yes or no and do not take or
return a time.

Android stores the time in milliseconds, in the same write as the receipt. Its
drain sends in two places, the first attempt and the attempt after a lookup
found no receipt, and reads the clock just before each. Android does not show
the time yet, because it has no screen for a single report.
