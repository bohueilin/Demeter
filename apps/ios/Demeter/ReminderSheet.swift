import DemeterCore
import SwiftUI

/// The bell: turn a time on, and it is saved.
struct ReminderSheet: View {
    let limitId: String
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if let state = model.data.windowStates().first(where: { $0.window.id == limitId }),
                   let tool = model.data.account(state.window.accountId) {
                    times(state, tool)
                }
            }
            .navigationTitle("Remind me")
            .navigationBarTitleDisplayMode(.inline)
            // Not a confirmation action: newer iOS fills that with gold, under white text.
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() }.fontWeight(.semibold) } }
        }
        .presentationDetents([.medium, .large])
    }

    private func times(_ state: WindowState, _ tool: MonitoredAccount) -> some View {
        let limit = state.window
        let rule = model.data.rule(forWindow: limitId)
        let quick = ReminderRule.quickLeads(for: limit)
        let others = (rule?.leadMinutes ?? []).filter { !quick.contains($0) }
        return List {
            Group {
                PermissionNotice()
                Section {
                    ForEach(quick, id: \.self) { LeadToggle(lead: $0, limit: limit) }
                } header: {
                    SectionTitle("\(tool.nickname) · \(limit.label)")
                } footer: {
                    if model.canNotify, let rule, !others.isEmpty {
                        SectionText((rule.enabled ? "Also on: " : "Turning one on also brings back: ") + TimeFormat.leadsDescription(others))
                    }
                }
                .disabled(model.permission == .denied)
                if model.canNotify {
                    NavigationLink("More options") { ReminderOptions(state: state, tool: tool) }
                }
            }
            .listRowBackground(Color.card)
        }
        .pageLook()
    }
}

private struct LeadToggle: View {
    let lead: Int
    let limit: UsageWindow
    @Environment(AppModel.self) private var model

    var body: some View {
        let rule = model.data.rule(forWindow: limit.id)
        // Off without permission, whatever was chosen: nothing would come.
        let isOn = model.canNotify && rule?.enabled == true && rule?.leadMinutes.contains(lead) == true
        Toggle(TimeFormat.leadChipLabel(lead), isOn: Binding { isOn } set: { on in
            Task { await model.setLead(lead, on: on, for: limit) }
        })
        .tint(.harvest)
    }
}

/// Everything about one limit's reminders, with a preview of what they would say. Each change is saved at once.
private struct ReminderOptions: View {
    let state: WindowState
    let tool: MonitoredAccount
    @Environment(AppModel.self) private var model

    var body: some View {
        let limit = state.window
        let rule = model.data.rule(forWindow: limit.id)
        List {
            Group {
                NavigationLink { times } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("When")
                        Text(rule?.enabled == true ? TimeFormat.leadsDescription(rule!.leadMinutes) : "Never")
                            .font(.subheadline).foregroundStyle(Color.quiet)
                    }
                }
                if let rule, rule.enabled { options(rule) }
            }
            .listRowBackground(Color.card)
        }
        .pageLook()
        .navigationTitle("Reminders")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var times: some View {
        let length = state.window.effectiveDuration ?? .infinity
        let chosen = model.data.rule(forWindow: state.window.id)?.leadMinutes ?? []
        return List {
            ForEach(ReminderRule.leadChoices.filter { Double($0) * 60 < length || chosen.contains($0) }, id: \.self) {
                LeadToggle(lead: $0, limit: state.window)
            }
            .listRowBackground(Color.card)
        }
        .pageLook()
        .navigationTitle("When")
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private func options(_ rule: ReminderRule) -> some View {
        Section {
            Toggle("Quiet from 10 PM to 7 AM", isOn: Binding { rule.quietStartMinuteOfDay != nil } set: { on in
                save(rule) {
                    $0.quietStartMinuteOfDay = on ? 22 * 60 : nil
                    $0.quietEndMinuteOfDay = on ? 7 * 60 : nil
                }
            })
        } footer: {
            SectionText("Night reminders wait until morning, or come just before the reset.")
        }
        Section {
            Picker("Only if at least this much is left", selection: Binding { rule.minRemainingPercent } set: { percent in
                save(rule) { $0.minRemainingPercent = percent }
            }) {
                ForEach([0, 1, 10, 25, 50], id: \.self) { Text($0 == 0 ? "Any amount" : "\($0)%") }
            }
            Toggle("Also when the amount isn't known", isOn: Binding { rule.remindWhenUnknown } set: { on in
                save(rule) { $0.remindWhenUnknown = on }
            })
        } footer: {
            SectionText("When it isn't known, the reminder only says when it resets.")
        }
        Section {
            Picker("If your number is old", selection: Binding { rule.evidencePolicy } set: { policy in
                save(rule) { $0.evidencePolicy = policy }
            }) {
                ForEach(EvidencePolicy.allCases, id: \.self) { Text($0.displayLabel) }
            }
            .pickerStyle(.inline)
            .labelsHidden()
        } header: {
            SectionTitle("If your number is old")
        } footer: {
            SectionText(rule.evidencePolicy.description)
        }
        Section {
            let preview = Words.reminderPreview(tool.nickname, state, rule, now: model.now)
            VStack(alignment: .leading, spacing: 2) {
                Text(preview.title).font(.headline)
                Text(preview.body).font(.subheadline)
            }
            .accessibilityElement(children: .combine)
        } header: {
            SectionTitle("What it would say now")
        }
    }

    private func save(_ rule: ReminderRule, _ edit: (inout ReminderRule) -> Void) {
        var edited = rule
        edit(&edited)
        model.change { $0.saveRule(edited) }
    }
}
