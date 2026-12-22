package com.wyn.expensetracker;

import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Add a savings goal, put money towards one, or change it. */
final class GoalDialog {
    private GoalDialog() {}

    /** @param goal the goal to open, or null to add one */
    static void open(SharedState state, SavingsGoal goal) {
        TextField first = new TextField();
        FormDialog form = form(state, goal, first);
        form.show(first);
    }

    static FormDialog form(SharedState state, SavingsGoal goal, TextField first) {
        TextField name = goal == null ? first : new TextField(goal.getName());
        TextField money = goal == null ? new TextField() : first;
        TextField target = new TextField(goal == null ? "" : UIUtils.formatAmountForEdit(goal.getTargetAmount()));
        DatePicker deadline = new DatePicker(goal == null ? null : goal.getDeadline());
        name.setPromptText("e.g. Emergency fund");
        target.setPromptText("e.g. 20000");
        money.setPromptText("0.00");
        deadline.setPromptText("No date");

        FormDialog form = new FormDialog(state.getStage(), goal == null ? "New savings goal" : goal.getName(),
            goal == null ? "Add goal" : "Save");
        if (goal != null) form.add(FormDialog.field("Add money", money));
        form.add(FormDialog.field("Name", name))
            .row(FormDialog.field("Target", target), FormDialog.field("By (optional)", deadline));
        if (goal == null) {
            form.add(FormDialog.field("Saved already (optional)", money));
        } else {
            Button delete = Ui.button("Delete goal", "ghost-danger-button", () -> {
                form.close();
                delete(state, goal);
            });
            form.add(new HBox(delete));
        }

        return form.onSubmit(() -> {
            if (name.getText().isBlank()) return "Give the goal a name.";
            Double wanted = UIUtils.parseAmount(target.getText());
            if (wanted == null || wanted <= 0) return "Enter the amount you want to save, like 20000.";
            Double added = money.getText().isBlank() ? Double.valueOf(0) : UIUtils.parseAmount(money.getText());
            if (added == null || added < 0) return "The money to add needs to be an amount, like 500.";

            SavingsGoal updated = goal == null
                ? new SavingsGoal("GOAL-" + UUID.randomUUID().toString().substring(0, 8), name.getText().trim(), wanted,
                    deadline.getValue(), 0, LocalDate.now())
                : new SavingsGoal(goal.getId(), name.getText().trim(), wanted, deadline.getValue(),
                    goal.getMonthlyTarget(), goal.getCreatedDate());
            List<SavingsGoal> goals = new ArrayList<>(state.getSavingsGoals());
            if (goal == null) goals.add(updated); else goals.set(goals.indexOf(goal), updated);
            List<GoalContribution> contributions = new ArrayList<>(state.getGoalContributions());
            if (added > 0) contributions.add(new GoalContribution(updated.getId(), added, LocalDate.now(), ""));
            String problem = save(state, goals, contributions);
            if (problem == null) {
                Toast.show(goal == null ? "Goal added" : added > 0
                    ? "Added " + UIUtils.fmt(added, state.getCurrencySymbol()) + " to " + updated.getName() : "Goal saved");
            }
            return problem;
        });
    }

    private static void delete(SharedState state, SavingsGoal goal) {
        List<SavingsGoal> goals = new ArrayList<>(state.getSavingsGoals());
        List<GoalContribution> contributions = new ArrayList<>(state.getGoalContributions());
        List<SavingsGoal> without = new ArrayList<>(goals);
        without.remove(goal);
        String problem = save(state, without, contributions.stream().filter(c -> !c.getGoalId().equals(goal.getId())).toList());
        if (problem != null) Toast.show(problem);
        else Toast.show("Deleted " + goal.getName(), "Undo", () -> {
            // Put back only this goal, in case others changed since.
            List<SavingsGoal> back = new ArrayList<>(state.getSavingsGoals());
            back.add(Math.min(goals.indexOf(goal), back.size()), goal);
            List<GoalContribution> money = new ArrayList<>(state.getGoalContributions());
            contributions.stream().filter(c -> c.getGoalId().equals(goal.getId())).forEach(money::add);
            String failed = save(state, back, money);
            if (failed != null) Toast.show(failed);
        });
    }

    /** Saves first, so what's on screen is always what's in the files. */
    private static String save(SharedState state, List<SavingsGoal> goals, List<GoalContribution> contributions) {
        try {
            state.getStorage().saveGoals(goals);
            state.getStorage().saveGoalContributions(contributions);
        } catch (IOException e) {
            return "Couldn't save: " + e.getMessage();
        }
        state.getSavingsGoals().setAll(goals);
        state.getGoalContributions().setAll(contributions);
        state.requestRefresh();
        return null;
    }
}
