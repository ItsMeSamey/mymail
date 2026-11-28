"""Instruction-level regression checks for the separately optimized reader runner."""
import unittest
import copy
from check_reader_runner_abi import BEGIN, END, ENABLE, CTOR, TRACE, LAMBDA, AJR, LAZIES, FACADE, FUNCTION, LAZY, CREATE, GET, CALL, DIR_CTOR, required_sites, parse, issues
expected = required_sites()
target = ({TRACE: (1, None), LAMBDA: (1, None)}, set(), {k: (1 if k == CTOR else 9, 1) for k in [BEGIN, END, ENABLE, CTOR]})
runner = ({owner: (1, LAMBDA) for owner in LAZIES}, set([BEGIN, END, ENABLE, CTOR]), {c: (1, 1) for c in expected})

PART = 'Lkotlin/LazyKt__LazyJVMKt;'
target[0].update({FACADE: (1, PART, ()), PART: (0, 'Ljava/lang/Object;', ()),
                  FUNCTION: (0x201, None, ()), LAZY: (0x201, None, ())})
target[2].update({(PART, *CREATE[1:]): (9, 1), GET: (0x401, 0), CALL: (0x401, 0)})
for cl in LAZIES:
    runner[0][cl] = (1, LAMBDA, (FUNCTION,))
    runner[2][cl, *CALL[1:]] = (1, 1)

def render():
    rows = []
    for (owner, method, proto), instructions in expected.items():
        rows += [f"  Class descriptor  : '{owner}'", f"      name          : '{method}'", f"      type          : '{proto}'"]
        for opcode, (cl, name, desc) in sorted(instructions):
            code = {'invoke-direct':'7010', 'invoke-static':'7110', 'invoke-interface':'7210'}[opcode]
            rows.append(f'000100: {code} 0000 0000 |0000: {opcode} {{v0}}, {cl}.{name}:{desc} // method@0001')
            if (owner, method, proto) == DIR_CTOR:
                rows.append(rows[-1])
    return rows

class ReaderRunnerAbiTest(unittest.TestCase):

    def test_static_factory_must_be_on_the_actual_superclass_path(self):
        for superclass in ['Lunrelated;', FACADE]:
            with self.subTest(superclass=superclass):
                bad = copy.deepcopy(target)
                bad[0][FACADE] = (1, superclass, ())
                self.assertTrue(issues(bad, runner, parse(render())))
        bad = copy.deepcopy(target)
        bad[2][CREATE] = (1, 1)
        self.assertTrue(issues(bad, runner, parse(render())))

    def test_lazy_delegate_callback_and_getter_are_live(self):
        bad = copy.deepcopy(runner)
        del bad[2][LAZIES[0], *CALL[1:]]
        self.assertTrue(issues(target, bad, parse(render())))
        bad = copy.deepcopy(target)
        del bad[2][GET]
        self.assertTrue(issues(bad, runner, parse(render())))

    def test_complete_startup_edges(self):
        self.assertEqual([], issues(target, runner, parse(render())))

    def test_each_instruction_is_required_even_when_method_ids_survive(self):
        rows = render()
        for index, line in enumerate(rows):
            if '|0000: invoke-' in line:
                with self.subTest(index=index):
                    self.assertTrue(issues(target, runner, parse(rows[:index] + rows[index + 1:])))

    def test_both_runner_lambdas_must_extend_target_lambda(self):
        for lazy in LAZIES:
            with self.subTest(lazy=lazy):
                altered = copy.deepcopy(runner)
                altered[0][lazy] = (1, 'Ljava/lang/Object;', (FUNCTION,))
                self.assertTrue(issues(target, altered, parse(render())))

    def test_target_class_flags(self):
        for owner, flags in [(LAMBDA, 0), (LAMBDA, 17), (LAMBDA, 513), (TRACE, 0)]:
            with self.subTest(owner=owner, flags=flags):
                altered = copy.deepcopy(target)
                altered[0][owner] = (flags, None)
                self.assertTrue(issues(altered, runner, parse(render())))

    def test_matching_reference_in_another_caller_is_insufficient(self):
        rows = [line.replace("name          : 'sendStatus'", "name          : 'other'") for line in render()]
        self.assertTrue(issues(target, runner, parse(rows)))

    def test_wrong_invocation_opcode(self):
        rows = render()
        index = next((i for i, line in enumerate(rows) if 'invoke-static ' in line))
        rows[index] = rows[index].replace('7110', '7010').replace('invoke-static', 'invoke-direct')
        self.assertTrue(issues(target, runner, parse(rows)))
if __name__ == '__main__':
    unittest.main()
