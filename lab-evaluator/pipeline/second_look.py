"""v0 0.4: a small agent for a mark that was lowered for something that is not the student's fault.

Until 0.3 the model then wrote the whole answer about the marks once more. Here it judges only the marks in question. Before that it may choose
a tool itself, at most twice: let Python follow one of the student's programs with other values, or read what the teacher's notes say about a question.
The tools only read. Nothing of the student is executed, and no other student can be asked about.

    think --(wants a tool)--> use_tool --> think        think --(gives the marks)--> end
"""
import ast
import json
import operator
from typing import Annotated, Literal, TypedDict

import jsonschema

from . import follow, trace
from .code_reader import compact
from .llm import ask, Review
from .short_report import mark_of

LOOKS, VALUES, SHOWN = 2, 8, 600


class Look(TypedDict):
    facts: Annotated[list, operator.add]
    answer: dict


def tools_for(submission, notes):
    """LangChain tools for this student. A tool that could not say anything is not offered.

    notes: {question number: (label, text)} from the semantic search."""
    from langchain_core.tools import StructuredTool
    from pydantic import create_model, Field
    found = []
    programs = {}
    for name, code in submission.texts.items():
        if name.lower().endswith(".py"):
            try:
                programs[name] = ast.parse(code)
            except (SyntaxError, ValueError, RecursionError):
                pass
    if programs:
        def follow_program(file, values):
            result = follow.once(programs[file], 0, tuple(values[:VALUES]))
            if result is None:
                return f"Python cannot follow {file}."
            typed, output, error = result
            return f"{file} with {', '.join(typed) or 'no input'} shows: {trace.said(output, error)[:SHOWN]}"
        found.append(StructuredTool.from_function(follow_program, name="follow_program", description="What one of the student's Python programs shows for values that you choose. "
                     "values: one text for each input().", args_schema=create_model("FollowProgram", file=(Literal[tuple(programs)], ...), values=(list[str], Field(max_length=VALUES)))))
    if notes:
        def read_notes(question):
            label, text = notes[question]
            return f"{label} about question {question}: {text[:SHOWN * 2]}"
        found.append(StructuredTool.from_function(read_notes, name="read_notes", description="What the teacher's notes say about a question.",
                                                  args_schema=create_model("ReadNotes", question=(Literal[tuple(notes)], ...))))
    return found


def form_of(tool):
    """The JSON form of a call. The model can only name files and questions that exist."""
    fields = tool.args_schema.model_json_schema()["properties"]
    clean = {n: {k: v for k, v in f.items() if k != "title"} for n, f in fields.items()}
    for field in clean.values():
        if field.get("type") == "array":
            field["items"] = dict(type="string", maxLength=60)
        if "const" in field:  # one file only
            field["enum"] = [field.pop("const")]
    return dict(type="object", additionalProperties=False, required=["tool", *clean], properties=dict(tool=dict(enum=[tool.name]), **clean))


def text_for(doubts, short, tools, facts, left):
    rows = ["\n<second_look>\nYou have judged this submission already. Some of your marks were lowered for something that is not the student's fault:"]
    for reason, marks in doubts:
        for label in marks:
            mark = mark_of(short, label)
            rows.append(f"- {label}: you gave {mark['score']} of 20 with this reason: {json.dumps(mark['reason'], ensure_ascii=False)} It names {reason}.")
    rows.append("Judge only these marks again. Read every strange word of the record as the right word, as if the page were clean, and give each mark the score that the work then deserves. "
                "A real gap in the work still counts.")
    if facts:
        rows.append("You looked this up:\n" + "\n".join(f"- {f}" for f in facts).replace("<", "&lt;"))
    if left and tools:
        rows.append(f"When it helps you to decide, you may first look something up, {'once' if left == 1 else 'at most twice'}:\n"
                    + "\n".join(f"- {t.name}: {t.description}" for t in tools) + "\nOtherwise give the marks now.")
    return "\n".join(rows) + "\n</second_look>\n"


def graph(think, use_tool):
    from langgraph.graph import END, START, StateGraph
    made = StateGraph(Look)
    made.add_node("think", think)
    made.add_node("use_tool", use_tool)
    made.add_edge(START, "think")
    made.add_conditional_edges("think", lambda state: "use_tool" if "tool" in state["answer"] else END, ["use_tool", END])
    made.add_edge("use_tool", "think")
    return made.compile()


def judge(client, prompt, request, short, doubts, mark, tools, log, guard):
    """{mark: the new mark}, or {} when the model gives no usable answer. Then the first marks stand.

    mark: the form of one mark."""
    labels = list(dict.fromkeys(label for _, marks in doubts for label in marks))
    final = dict(type="object", additionalProperties=False, required=["marks"], properties=dict(marks=dict(
        type="object", additionalProperties=False, required=labels, properties={label: mark for label in labels})))
    by_name = {t.name: t for t in tools}

    def think(state):
        left = LOOKS - len(state["facts"])
        offered = tools if left > 0 else []
        wanted = dict(anyOf=[*map(form_of, offered), final]) if offered else final

        def check(answer):
            return [f"schema: {e.json_path}: {e.message[:200]}" for e in jsonschema.Draft202012Validator(wanted).iter_errors(answer)]
        # The long part stands first and is the same as before, so the model has read it already.
        text = request + text_for(doubts, short, offered, state["facts"], left) + f"<output_schema>\n{compact(wanted)}\n</output_schema>\n"
        return dict(answer=ask(client, prompt, text, wanted, check, log, guard, limit=300 + 420 * len(labels), retries=0))

    def use_tool(state):
        call = dict(state["answer"])
        return dict(facts=[by_name[call.pop("tool")].invoke(call)])
    try:
        return graph(think, use_tool).invoke(dict(facts=[], answer={}))["answer"]["marks"]
    except Review:
        return {}
