# Coding lessons

A full read of the app, shared and test code found each of these patterns more than once. Each one names what to do next time. No check enforces them yet, so use the list when you write or review a change.

## Failures

- **Handle every result that reports a failure.** Saving a file, asking the system for random bytes and starting a transfer can all fail. Decide what the caller does then before you write the call. An ignored result shows up later, somewhere else.
- **Record success when the success arrives.** If code marks something as done when it asks for it, a failed request is never tried again. Change the state in the callback that confirms it.
- **Keep a rejected value out of everything that follows.** Put the checked value in its own type or variable, and let later steps accept only that one.
- **Give back what you took on every way out.** Put the place that takes a slot and the place that returns it in one function, so an early return cannot skip the second.
- **Fix the copies on the same day.** Copied code copies its mistakes. After a fix, search for the same lines in the other app and in `shared/`, and move the decision to `shared/` if both apps need it.

## Tests

- **For stored data, test the round trip.** Save it, start again and read it back through the production checks. A test of the calculation alone stays green when the app cannot read its own file.
- **Look for a fixture before you write one.** Oversized test setup was the second largest group of lines that could go. The same signed input had been built in more than one place.
- **Do not repeat a test one level up.** If a lower test already fails for the fault, the screen test should cover only what the lower one cannot see.

## Leftovers

- **Remove a feature with everything that served it.** When you drop a screen or a flow, delete the parts that only tests still call. A test that calls a part does not make it used.
- **Do not add comments that retell the code or its history.** This was the largest group. History belongs in the pull request, and a rule belongs in a test or a check. A comment is right for a licence, a public API contract, a directive that a tool reads, behavior forced by a platform or a specification, and a link to the issue or RFC behind a constraint.

## Reviews with generated findings

- **Ask a second reader to prove that the code is needed.** Of the lines first reported as removable, about one in five had to stay.
- **List the files that were not read.** A reader that does not know a file was left out reports it as missing.
