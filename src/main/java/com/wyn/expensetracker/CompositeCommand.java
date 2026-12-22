package com.wyn.expensetracker;

import java.util.List;

/** Several commands that are done, undone and redone as one step. */
final class CompositeCommand implements Command {
    private final List<Command> steps;

    CompositeCommand(List<? extends Command> steps) { this.steps = List.copyOf(steps); }

    @Override
    public void execute() {
        int done = 0;
        try {
            for (Command step : steps) {
                step.execute();
                done++;
            }
        } catch (RuntimeException e) {
            // All or nothing: put back what already ran before reporting the failure.
            undoFirst(done);
            throw e;
        }
    }

    @Override
    public void undo() { undoFirst(steps.size()); }

    private void undoFirst(int count) {
        for (int i = count - 1; i >= 0; i--) steps.get(i).undo();
    }
}
